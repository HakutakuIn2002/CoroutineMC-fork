package com.github.kusa233.coroutinemc.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * EnchantingTableBlockEntity.RANDOM is a single static RandomSource shared by
 * every enchanting table and created by RandomSource.create(), a
 * LegacyRandomSource whose ThreadingDetector throws as soon as two threads
 * advance it at the same time (the CAS on the seed fails). With async block
 * entities, tables in different chunks tick on different workers, so
 * bookAnimationTick can call RANDOM.nextInt from two threads at once. The
 * source is swapped for the thread-safe implementation instead. It is seeded
 * the same way (generateUniqueSeed) and vanilla already uses this
 * implementation for Level.soundSeedGenerator.
 */
@Mixin(EnchantingTableBlockEntity.class)
public abstract class EnchantingTableBlockEntityMixin {

    @WrapOperation(
            method = "<clinit>()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/util/RandomSource;create()Lnet/minecraft/util/RandomSource;"
            )
    )
    private static RandomSource coroutinemc$threadSafeBookRandom(Operation<RandomSource> original) {
        return RandomSource.createThreadSafe();
    }
}
