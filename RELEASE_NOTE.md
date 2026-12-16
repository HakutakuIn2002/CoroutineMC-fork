# CoroutineMC 1.0.0-rc12

## Added

- **race_entity_retry (default on)**: an entity tick aborted by a
  concurrent position sort race (TimSort's "Comparison method violates its
  general contract!" — another worker moved an entity while vanilla sorted
  live positions) is retried once on the same worker instead of being
  silently dropped; a retry that races again is dropped and counted (bare
  `/coroutinemc` shows the count). `/coroutinemc race_entity_retry`
  toggles it at runtime.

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
