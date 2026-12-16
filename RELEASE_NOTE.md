# CoroutineMC 1.0.0-rc12

## Added

- **neighbor_entity_tick: border-intersecting entities tick in ONE group**:
  every border entity (its AABB strictly crossing one of its chunk column's
  edges) probes the phase's lock-free entity index with its own box, and
  every hit in a different ticking column unions the two chunks —
  transitively, via connected components. Each merged component ticks as
  ONE group, in vanilla order (the list is rebuilt by walking the original
  entity list, not by concatenating chunks). The probe is column- and
  section-bounded (the box's Y range visits only its own vertical
  sections, so entities stacked in other Y layers are never candidates)
  and finds crossing×interior pairs the earlier border-pairs design
  missed; the worker snapshot ring is computed from the pre-merge chunk
  keys so merged-in chunks keep their full ±4 coverage. Default off;
  requires atomic_chunk_tick; toggles at runtime via
  `/coroutinemc neighbor_entity_tick`.

- **race_entity_retry (default on)**: an entity tick aborted by a
  concurrent position sort race (TimSort's "Comparison method violates its
  general contract!" — another worker moved an entity while vanilla sorted
  live positions) is retried once on the same worker instead of being
  silently dropped; a retry that races again is dropped and counted (bare
  `/coroutinemc` shows the count). `/coroutinemc race_entity_retry`
  toggles it at runtime.

## Changed

- **atomic_chunk_tick now defaults to false**: dense chunks are split
  across groups (count-balanced) so every worker stays busy; same-chunk
  entities then tick concurrently and their interaction order is no longer
  vanilla. Set it to `true` when intra-chunk ordering matters. Existing
  config files that state the key explicitly are unaffected.

## Fixed

- **The phase barrier and round-trip waits overslept their parks**: all
  three waits (barrier heartbeat, worker round-trip, phase completion
  detection) were blind 50us `LockSupport.parkNanos` calls, and timed
  parks massively oversleep on some OS timers (measured avg 1.9ms, spikes
  to 80ms) — every phase end and every worker hop was noticed a park
  quantum late. They are now event-driven: the last group to finish and
  every round-trip submission hand the waiter a permit
  (`LockSupport.unpark`) that breaks the park instantly; the 50us
  heartbeat only paces the chunk-executor pump.

- **Lithium: ArrayIndexOutOfBoundsException in the entity-class-group
  lookup**: lithium's `getAllOfGroupType` lazily creates per-group buckets
  on the shared section copies, and the capture warm-up that should have
  pre-populated them was DEAD code — `EntityClassGroup` is a plain class
  whose instances live as static-final fields on holder classes, not enum
  constants, so the enumConstants-based lookup always returned null. Every
  section copy started the phase with cold group maps, and two workers
  first-touching the same (section, group) corrupted the fastutil map
  (`Reference2ReferenceArrayMap.put` — the crash). The warm-up now
  enumerates the group constants from their holder classes, and a
  degraded-mode guard serializes section consumers whenever lithium is
  present but the warm-up cannot be built.
