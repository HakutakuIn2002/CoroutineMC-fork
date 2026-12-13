# CoroutineMC 1.0.0-rc9

## Fixed

- **ConcurrentModificationException in LivingEntity.hurtServer (effect
  map) (#7)**: a pufferfish ticking on one worker stings a mob in another
  chunk group — hurtServer iterates the live HashMap view of
  `activeEffects` while the victim's own worker mutates it. The field is
  `private final`, so the map cannot be swapped for a concurrent one; a
  `@Redirect` on the constructor store fails with `IllegalAccessError`
  (final-field write outside `<init>`). Instead every one of the 17
  `Map` calls vanilla makes on `activeEffects` is wrapped and serialized
  on a lazily created per-entity monitor; `getActiveEffects` returns a
  copy taken under the lock; `tickEffects`' key iterator is redirected
  through a snapshot whose `remove()` deletes the live entry under the
  lock. All guarded sections are pure in-memory operations, so the lock
  can never wrap a server-thread hop.

- **ArrayIndexOutOfBoundsException in CombatTracker.recordDamage
  (cross-group damage bookkeeping) (#7)**: same pufferfish path, second
  casualty. Two workers concurrently record damage on a freshly spawned
  mob — the backing ArrayList starts as the shared EMPTY array and the
  first concurrent `add` can observe `size=1` against the stale
  zero-length array, skip the grow, and write out of bounds ("Index 1
  out of bounds for length 0"). recordDamage, recheckStatus and
  getDeathMessage are now whole-method synchronized on the tracker's
  own monitor (one tracker per entity); the guarded code is pure
  in-memory, no main-thread hop.

- **Entity.getVoicePitch crashed servers under load**: `Entity.random`
  is a `LegacyRandomSource` that throws on multi-thread access; the
  voice-pitch read (and every other entity RandomSource use) now goes
  through `RandomSource.createThreadSafe()`.

- **Enchanting table random was not thread-safe**: the static
  `EnchantingTableBlockEntity.RANDOM` (bookshelf glyph animation seed
  selection) is shared by every table on every worker; it is now
  thread-safe too.
