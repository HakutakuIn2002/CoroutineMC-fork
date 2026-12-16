package com.github.kusa233.coroutinemc.tick

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.util.Continuation
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import org.apache.logging.log4j.LogManager

/**
 * The neighbor_entity_tick grouping pass (entity phases only).
 *
 * A worker ticking an entity near a chunk boundary can reach into the
 * neighbouring chunk's entities during ITS tick (pufferfish sting →
 * hurtServer, flapping game events, …). With plain chunk-atomic grouping the
 * neighbour chunk usually belongs to a DIFFERENT group, so the victim's own
 * worker mutates it concurrently — the interaction class behind the rc9
 * effect-map/combat-tracker and rc10 game-event crashes.
 *
 * [merge] queries the phase's [EntityIndexSnapshot] — the same lock-free copy
 * the workers read — per BORDER entity: an entity whose AABB strictly
 * crosses one of its chunk column's borders probes the index with its own
 * box. The snapshot query is column- and SECTION-bounded (the box's Y range
 * only visits those vertical sections — entities stacked in other Y layers
 * are never candidates), and returns exactly the entities whose 3D AABBs
 * intersect the probed box; every hit in a different ticking column unions
 * the two chunks. Interior entities never probe: a box fully inside its own
 * column cannot intersect anything outside it, and a pair whose boxes meet
 * in the neighbour's interior is still found — from the CROSSING side (the
 * earlier border-pairs design missed exactly those crossing×interior
 * pairs). Entities up to 16 blocks wide (vanilla's maximum) are covered by
 * the per-probe skip ring, which widens the box's spanned columns by one on
 * each side for hit entities crossing INTO the span; a modded entity wider
 * than one chunk could slip past the skip and stay un-merged — same
 * behaviour as with the feature off.
 *
 * Chunks connected (transitively, via union-find) become ONE pseudo-chunk:
 * the merged list is rebuilt by walking the ORIGINAL items list, so its
 * entities keep their vanilla tick order relative to each other;
 * non-merged chunks keep their per-chunk vanilla order untouched.
 *
 * Coupling contract: pure grouping policy — inputs are the [ChunkGroups]
 * built by [groupByChunk], the items list that produced them, and the phase
 * index; nothing scheduler-internal is read. Groupings of non-Entity items
 * (block entity phases) pass through untouched. INVARIANT: the entity
 * phase's chunk key IS the entity's chunk position (see EntityTickListMixin),
 * so hit entities map into the same union-find keyspace.
 */
object NeighborEntityMerger {
    private val LOGGER = LogManager.getLogger("CoroutineMC")

    /**
     * Collapses connected border chunks in [groups] in place. No-op for
     * groupings that hold no entities (or fewer than two chunks), so the
     * caller does not need to know the item type.
     */
    fun merge(groups: ChunkGroups<*>, items: List<*>, index: EntityIndexSnapshot) {
        val keys = groups.keys
        if (keys.size < 2) return
        // Entity phases only: peek one item — block entities are not Entity
        // and pass straight through.
        val sample = items.firstOrNull() ?: return
        if (sample !is Entity) return
        @Suppress("UNCHECKED_CAST")
        val byKey = groups.byKey as Long2ObjectOpenHashMap<ArrayList<Entity>>
        @Suppress("UNCHECKED_CAST")
        val entities = items as List<Entity>

        // Union-find over chunk keys.
        val parent = Long2LongOpenHashMap(keys.size)
        val ticking = LongOpenHashSet(keys.size)
        for (key in keys) {
            parent.put(key, key)
            ticking.add(key)
        }
        fun find(k: Long): Long {
            var root = k
            while (parent.get(root) != root) root = parent.get(root)
            var cur = k
            while (parent.get(cur) != root) {
                val next = parent.get(cur)
                parent.put(cur, root)
                cur = next
            }
            return root
        }
        fun union(a: Long, b: Long) {
            val ra = find(a)
            val rb = find(b)
            if (ra == rb) return
            // Smaller key becomes the root so a component's representative is
            // stable and the emission below can walk [keys] once, in order.
            if (ra < rb) parent.put(rb, ra) else parent.put(ra, rb)
        }

        // Per chunk, every BORDER entity (AABB strictly crossing one of the
        // column's four borders) probes the index with its own box; hits in
        // other ticking columns union the chunks. Removed entities tick no
        // further and are skipped on both sides.
        for (key in keys) {
            val chunkX = ChunkPos.getX(key)
            val chunkZ = ChunkPos.getZ(key)
            val colMinX = (chunkX shl 4).toDouble()
            val colMaxX = colMinX + 16.0
            val colMinZ = (chunkZ shl 4).toDouble()
            val colMaxZ = colMinZ + 16.0
            for (entity in byKey.get(key)!!) {
                if (entity.isRemoved()) continue
                val box = entity.boundingBox
                if (box.minX >= colMinX && box.maxX <= colMaxX &&
                    box.minZ >= colMinZ && box.maxZ <= colMaxZ
                ) continue // interior — cannot intersect anything outside its column
                // Skip ring: a probe can only find hits whose column lies
                // within the box's spanned columns widened by one (a hit's
                // AABB crosses INTO the span, putting its key column at most
                // one column beyond it). Once every ticking column in that
                // ring already shares this chunk's component, the probe
                // cannot produce a new union.
                val bx0 = Mth.floor(box.minX) shr 4
                val bx1 = Mth.floor(box.maxX) shr 4
                val bz0 = Mth.floor(box.minZ) shr 4
                val bz1 = Mth.floor(box.maxZ) shr 4
                val rootA = find(key)
                var skip = true
                outer@ for (cx in bx0 - 1..bx1 + 1) {
                    for (cz in bz0 - 1..bz1 + 1) {
                        val neighbor = ChunkPos.pack(cx, cz)
                        if (neighbor == key || !ticking.contains(neighbor)) continue
                        if (find(neighbor) != rootA) {
                            skip = false
                            break@outer
                        }
                    }
                }
                if (skip) continue
                index.getEntities(box) { hit ->
                    if (!hit.isRemoved) {
                        val hitKey = hit.chunkPosition().pack()
                        if (hitKey != key && ticking.contains(hitKey)) {
                            union(key, hitKey)
                        }
                    }
                    Continuation.CONTINUE
                }
            }
        }

        // Roots with more than one member chunk are the merged components.
        val componentMembers = Long2ObjectOpenHashMap<ArrayList<Long>>()
        for (key in keys) {
            val root = find(key)
            var members = componentMembers.get(root)
            if (members == null) {
                members = ArrayList()
                componentMembers.put(root, members)
            }
            members.add(key)
        }
        val multiRoots = LongOpenHashSet()
        for (entry in componentMembers) {
            if (entry.value.size > 1) multiRoots.add(entry.key)
        }
        if (multiRoots.isEmpty()) return // nothing merged — leave the grouping untouched

        // Roots keep their slot in [keys] order; multi roots get FRESH lists
        // so the items walk below can rebuild them in vanilla order. Non-root
        // members are folded into their root's list exactly once.
        val newKeys = ArrayList<Long>(keys.size)
        val rewritten = Long2ObjectOpenHashMap<ArrayList<Entity>>(keys.size)
        for (key in keys) {
            if (find(key) != key) continue
            if (multiRoots.contains(key)) {
                rewritten.put(key, ArrayList())
            } else {
                rewritten.put(key, byKey.get(key)!!)
            }
            newKeys.add(key)
        }
        // Vanilla-order fill: walk the ORIGINAL items list; each entity of a
        // merged component lands in its component's list in the same
        // relative order vanilla would tick it. Singleton chunks keep their
        // untouched byKey list and must NOT be appended to here.
        for (entity in entities) {
            val entityKey = entity.chunkPosition().pack()
            if (!parent.containsKey(entityKey)) continue
            val root = find(entityKey)
            if (!multiRoots.contains(root)) continue
            rewritten.get(root)!!.add(entity)
        }
        byKey.clear()
        for (entry in rewritten) byKey.put(entry.key, entry.value)
        keys.clear()
        keys.addAll(newKeys)
        LOGGER.debug("neighbor_entity_tick: merged ticking chunks into {} groups", newKeys.size)
    }
}
