package com.github.kusa233.coroutinemc.mixin;

import net.minecraft.world.damagesource.CombatTracker;
import org.spongepowered.asm.mixin.Mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

/**
 * A worker ticking an entity in chunk group A may damage an entity in
 * another chunk group B — e.g. a pufferfish's aiStep -> touch(mob) ->
 * mob.hurtServer(...). The victim then runs recordDamage on ITS worker,
 * while the victim's own regular tick (LivingEntity.tick -> recheckStatus)
 * and death paths (die -> getDeathMessage, remove -> recheckStatus) run on
 * the victim's own worker too. recordDamage appends to the plain ArrayList
 * entries while a concurrent recheckStatus clears it, which corrupts the
 * list's internal state (ArrayIndexOutOfBoundsException from ArrayList.add
 * in a collapsed resize window).
 *
 * <p>Both methods are self-contained, pure in-memory state updates on this
 * tracker (no server-thread hop, no lock-ordering interaction with
 * TickScheduler.LOCK), so each call is simply serialized on the tracker's
 * own monitor. Combat-tracking precision is not affected: the operations
 * were already interleaved arbitrarily in vanilla; they are only made
 * atomic now.</p>
 */
@Mixin(CombatTracker.class)
public abstract class CombatTrackerMixin {

    @WrapMethod(method = "recordDamage(Lnet/minecraft/world/damagesource/DamageSource;F)V")
    private void coroutinemc$recordDamage(net.minecraft.world.damagesource.DamageSource source, float amount, Operation<Void> original) {
        synchronized (this) {
            original.call(source, amount);
        }
    }

    @WrapMethod(method = "recheckStatus()V")
    private void coroutinemc$recheckStatus(Operation<Void> original) {
        synchronized (this) {
            original.call();
        }
    }

    @WrapMethod(method = "getDeathMessage()Lnet/minecraft/network/chat/Component;")
    private net.minecraft.network.chat.Component coroutinemc$getDeathMessage(Operation<net.minecraft.network.chat.Component> original) {
        synchronized (this) {
            return original.call();
        }
    }
}
