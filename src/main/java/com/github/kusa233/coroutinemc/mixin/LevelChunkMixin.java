package com.github.kusa233.coroutinemc.mixin;

import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gameevent.GameEventListenerRegistry;
import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

/**
 * LevelChunk.getListenerRegistry lazily creates the per-section game event
 * listener registry with a fastutil Int2ObjectMap.computeIfAbsent — a WRITE
 * on every cold read. Vanilla only ever calls it from the server thread.
 * With grouped ticks, a game event posted near a chunk border (the radius
 * reaches into neighboring chunks, e.g. a bat's wing flap) makes the worker
 * of each bordering chunk group call getListenerRegistry on the SAME
 * neighbor chunk concurrently. fastutil open-hash maps are not thread-safe:
 * during a resize the key and value ARRAY FIELDS are swapped in two
 * separate stores, so a racing find() can see the new key array with the
 * old (null-slot) value array and return null — the vanilla
 * GameEventDispatcher.post then dereferences the null registry and crashes
 * ("visitInRangeListeners ... because the return value of
 * getListenerRegistry(int) is null").
 *
 * <p>The lazy create is a tiny pure in-memory operation (map insert plus a
 * registry allocation — no main-thread hop), so the whole call is simply
 * serialized on the chunk's own monitor. Outside grouped ticks everything
 * stays single-threaded as in vanilla; registry register/unregister (sculk
 * sensor load/unload) only happen on the server thread between phases and
 * never overlap with workers.</p>
 */
@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin {

    @WrapMethod(method = "getListenerRegistry(I)Lnet/minecraft/world/level/gameevent/GameEventListenerRegistry;")
    private GameEventListenerRegistry coroutinemc$lockedListenerRegistry(int y, Operation<GameEventListenerRegistry> original) {
        synchronized (this) {
            return original.call(y);
        }
    }
}
