package com.ashvehicles.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.ashvehicles.entity.CorridorClaim;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraftforge.common.world.ForgeChunkManager;

/** Forge's chunk manager waits for the chunk it forces; a corridor claim must not. */
@Mixin(value = ForgeChunkManager.class, remap = false)
public abstract class CorridorTicketMixin {
    @Redirect(method = "forceChunk(Lnet/minecraft/server/level/ServerLevel;Ljava/lang/String;"
            + "Ljava/lang/Comparable;IIZZLnet/minecraft/server/level/TicketType;Ljava/util/function/Function;)Z",
            at = @At(value = "INVOKE", remap = true,
                    target = "Lnet/minecraft/server/level/ServerLevel;getChunk(II)"
                            + "Lnet/minecraft/world/level/chunk/LevelChunk;"))
    private static LevelChunk ashvehicles$dontWaitForTheGround(ServerLevel level, int chunkX, int chunkZ) {
        return CorridorClaim.inside() ? null : level.getChunk(chunkX, chunkZ);
    }
}
