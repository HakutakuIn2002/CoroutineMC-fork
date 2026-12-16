package com.github.kusa233.coroutinemc.tick

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import java.util.function.ToLongFunction

/**
 * Chunk-keyed grouping of one tick phase's items — the shared input of every
 * deal strategy in [TickScheduler.runGrouped].
 *
 * [byKey] maps each distinct chunk key to that chunk's items in ORIGINAL
 * vanilla order (the bucketing walk preserves the item list's order, and
 * [keys] lists the chunks in first-appearance order). The deal stages and
 * the snapshot capture downstream read these two structures; optional
 * pre-deal passes such as [NeighborEntityMerger] may rewrite BOTH in place
 * (e.g. collapse several chunks into one connected pseudo-chunk) as long as
 * the invariants hold: every [keys] entry has a non-empty [byKey] list, and
 * each list keeps its items' relative order.
 */
class ChunkGroups<T>(
    val byKey: Long2ObjectOpenHashMap<ArrayList<T>>,
    val keys: ArrayList<Long>,
)

/**
 * Buckets [items] by their chunk key ([keyOf]), preserving vanilla order
 * within each chunk and first-appearance order across chunks. Shared head
 * of [TickScheduler.runGrouped], kept free of scheduler state so grouping
 * policy (per-chunk, neighbor-merge, future strategies) can compose here
 * without touching the deal/barrier machinery.
 */
fun <T> groupByChunk(items: List<T>, keyOf: ToLongFunction<T>): ChunkGroups<T> {
    val byKey = Long2ObjectOpenHashMap<ArrayList<T>>()
    val keys = ArrayList<Long>()
    for (item in items) {
        val key = keyOf.applyAsLong(item)
        val list = byKey.get(key)
        if (list == null) {
            val fresh = ArrayList<T>()
            byKey.put(key, fresh)
            keys.add(key)
            fresh.add(item)
        } else {
            list.add(item)
        }
    }
    return ChunkGroups(byKey, keys)
}
