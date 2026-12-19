package com.ashvehicles.mixin;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.ParallelSurface;
import com.mojang.datafixers.util.Either;

import net.minecraft.Util;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

/** Builds the surface off the worldgen mailbox; on 1.20.1 the step is dispatched by ChunkStatus itself. */
@Mixin(ChunkStatus.class)
public abstract class SurfaceParallelMixin {
    @Inject(method = "generate", at = @At("HEAD"), cancellable = true)
    private void ashvehicles$buildSurfaceOffTheMailbox(Executor executor, ServerLevel level,
            ChunkGenerator generator, StructureTemplateManager templates, ThreadedLevelLightEngine light,
            Function<ChunkAccess, CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> full,
            List<ChunkAccess> cache,
            CallbackInfoReturnable<CompletableFuture<Either<ChunkAccess, ChunkHolder.ChunkLoadingFailure>>> callback) {
        ChunkStatus status = (ChunkStatus) (Object) this;

        if (status != ChunkStatus.SURFACE || !ParallelSurface.ENABLED) {
            return;
        }

        ChunkAccess chunk = cache.get(cache.size() / 2);

        callback.setReturnValue(CompletableFuture.supplyAsync(() -> {
            try {
                WorldGenRegion region = new WorldGenRegion(level, cache, status, 0);
                generator.buildSurface(region, level.structureManager().forWorldGenRegion(region),
                        level.getChunkSource().randomState(), chunk);

                if (chunk instanceof ProtoChunk proto && !proto.getStatus().isOrAfter(status)) {
                    proto.setStatus(status);
                }

                return Either.<ChunkAccess, ChunkHolder.ChunkLoadingFailure>left(chunk);
            } catch (Throwable failed) {
                AshVehicles.LOGGER.error("[chunk] surface generation failed at {}; suspect ParallelSurface first",
                        chunk.getPos(), failed);
                throw failed;
            }
        }, Util.backgroundExecutor()));
    }
}
