package com.github.kusa233.coroutinemc.tick

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import org.apache.logging.log4j.LogManager
import java.util.Arrays

/**
 * The neighbor_entity_tick grouping pass (entity phases only).
 *
 * A worker ticking an entity near a chunk boundary can reach into the
 * neighbouring chunk's entities during ITS tick (pufferfish sting →
 * hurtServer, flapping game events, …). With plain chunk-atomic grouping
 * the neighbour chunk usually belongs to a DIFFERENT group, so the victim's
 * own worker mutates it concurrently — the interaction class behind the
 * rc9 effect-map/combat-tracker and rc10 game-event crashes.
 *
 * [merge] unions every pair of ADJACENT chunk columns that share at least
 * one pair of entities whose AABBs intersect — the same predicate vanilla
 * uses for its own entity-vs-entity queries — and rewrites [ChunkGroups]
 * so each connected component becomes ONE pseudo-chunk: the component's
 * entity list is its member chunks' lists concatenated in [ChunkGroups.keys]
 * order (each chunk's internal vanilla order untouched). The atomic-chunk
 * deal in [TickScheduler.runGrouped] then lands the whole component in ONE
 * group, so every border interaction inside the component runs sequentially
 * in vanilla order — nothing at a border can be observed half-ticked by
 * another worker. Entities not intersecting anything across a border keep
 * the plain per-chunk deal.
 *
 * Coupling contract: pure grouping policy, no scheduler state — input and
 * output are only the [ChunkGroups] built by [groupByChunk]. Groupings of
 * non-Entity items (block entity phases) pass through untouched, which
 * lets runGrouped call this unconditionally behind the config flag.
 */
object NeighborEntityMerger {
    private val LOGGER = LogManager.getLogger("CoroutineMC")

    /**
     * Collapses connected border chunks in [groups] in place. No-op for
     * groupings that hold no entities (or fewer than two chunks), so the
     * caller does not need to know the item type.
     */
    fun merge(groups: ChunkGroups<*>) {
        val keys = groups.keys
        if (keys.size < 2) return
        // Entity phases only: peek one item — block entities are not Entity
        // and pass straight through.
        val sample = groups.byKey.values.iterator().next().firstOrNull() ?: return
        if (sample !is Entity) return
        @Suppress("UNCHECKED_CAST")
        val byKey = groups.byKey as Long2ObjectOpenHashMap<ArrayList<Entity>>

        // Pre-fetch each chunk's live entity boxes once (the same snapshot
        // the tick is about to use; positions do not change until workers
        // start). Removed entities are skipped — they tick no further.
        val boxes = Long2ObjectOpenHashMap<ArrayList<AABB>>(keys.size)
        for (key in keys) {
            val entities = byKey.get(key) ?: continue
            val list = ArrayList<AABB>(entities.size)
            for (entity in entities) {
                if (entity.isRemoved) continue
                list.add(entity.boundingBox)
            }
            if (list.isNotEmpty()) boxes.put(key, list)
        }
        if (boxes.size < 2) return

        // Union-find over chunk keys: every pair of ADJACENT chunk columns
        // sharing an intersecting entity-AABB pair joins one component.
        val parent = Long2LongOpenHashMap(keys.size)
        for (key in keys) parent.put(key, key)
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
            // Smaller key becomes the root so a component's representative
            // is stable and the emission below can walk [keys] once, in order.
            if (ra < rb) parent.put(rb, ra) else parent.put(ra, rb)
        }

        val boxKeys = boxes.keys.toLongArray()
        Arrays.sort(boxKeys)
        for (i in boxKeys.indices) {
            val keyA = boxKeys[i]
            val xa = ChunkPos.getX(keyA)
            val za = ChunkPos.getZ(keyA)
            for (j in i + 1 until boxKeys.size) {
                val keyB = boxKeys[j]
                if (find(keyA) == find(keyB)) continue
                val dx = ChunkPos.getX(keyB) - xa
                val dz = ChunkPos.getZ(keyB) - za
                if (dx * dx + dz * dz > 2) continue // not adjacent columns
                val boxesA = boxes.get(keyA)
                val boxesB = boxes.get(keyB)
                outer@ for (a in boxesA) {
                    for (b in boxesB) {
                        if (a.intersects(b)) {
                            union(keyA, keyB)
                            break@outer
                        }
                    }
                }
            }
        }

        // Rewrite the grouping so each multi-chunk component becomes ONE
        // list, emitted at its ROOT's position in [keys] order; non-root
        // members are folded into that emission exactly once.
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
        var mergedAny = false
        val newKeys = ArrayList<Long>(keys.size)
        val rewritten = Long2ObjectOpenHashMap<ArrayList<Entity>>(keys.size)
        for (key in keys) {
            val root = find(key)
            if (root != key) continue
            val members = componentMembers.get(key)
            if (members != null && members.size > 1) {
                val merged = ArrayList<Entity>()
                for (member in members) {
                    val list = byKey.get(member)
                    if (list != null) merged.addAll(list)
                }
                rewritten.put(key, merged)
                mergedAny = true
            } else {
                rewritten.put(key, byKey.get(key)!!)
            }
            newKeys.add(key)
        }
        if (mergedAny) {
            byKey.clear()
            for (entry in rewritten) byKey.put(entry.key, entry.value)
            keys.clear()
            keys.addAll(newKeys)
            LOGGER.debug("neighbor_entity_tick: merged ticking chunks into {} groups", newKeys.size)
        }
    }
}
