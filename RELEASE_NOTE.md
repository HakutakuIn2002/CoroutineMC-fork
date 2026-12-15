# CoroutineMC 1.0.0-rc10

## Fixed

- **NullPointerException when a game event crossed a chunk border (#8)**:
  a bat flapping its wings near a chunk edge posts a FLAP game event;
  GameEventDispatcher.post walks every chunk column within the event's
  notification radius — including columns that belong to OTHER chunk
  groups — and each visit calls LevelChunk.getListenerRegistry, which
  lazily creates the per-section listener registry with a fastutil
  computeIfAbsent. Two workers reaching into the same border chunk can
  run that lazy insert concurrently; the fastutil open-hash map then
  corrupts (a racing reader observes a just-published key slot before
  its value store lands and gets null back — the crash — or a same-key
  double insert inflates the size counter until rehash indexes past the
  array). getListenerRegistry is now whole-method synchronized on the
  chunk's own monitor; the guarded code is pure in-memory (map insert
  plus a registry allocation), so the lock never wraps a server-thread
  hop. This is the same cross-group family as the rc9 effect-map and
  combat-tracker fixes.
