package com.ashvehicles.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.ashvehicles.entity.FlightChunkOrder;

import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.entity.EntityAccess;

/**
 * Loads around where a pilot is going. 1.20.1 has no updateChunkTracking pass of its own: the ranges it sends
 * are built inside move and updatePlayerStatus from the player's block position, so that moves as well, or the
 * old and new squares would disagree every step.
 */
@Mixin(value = ChunkMap.class, priority = 1100)
public abstract class FlightChunkCentreMixin {
    @Shadow
    int viewDistance;

    @Redirect(method = {"updatePlayerStatus", "updatePlayerPos", "move"}, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/SectionPos;of(Lnet/minecraft/world/level/entity/EntityAccess;)"
                    + "Lnet/minecraft/core/SectionPos;"))
    private SectionPos ashvehicles$loadWhereWeAreGoing(EntityAccess entity) {
        if (!(entity instanceof ServerPlayer player)) {
            return SectionPos.of(entity);
        }

        return SectionPos.of(FlightChunkOrder.ahead(player, this.viewDistance),
                SectionPos.blockToSectionCoord(Mth.floor(player.getY())));
    }

    @Redirect(method = {"updatePlayerStatus", "move"}, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;getBlockX()I"))
    private int ashvehicles$aheadX(ServerPlayer player) {
        return FlightChunkOrder.ahead(player, this.viewDistance).getMiddleBlockX();
    }

    @Redirect(method = {"updatePlayerStatus", "move"}, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerPlayer;getBlockZ()I"))
    private int ashvehicles$aheadZ(ServerPlayer player) {
        return FlightChunkOrder.ahead(player, this.viewDistance).getMiddleBlockZ();
    }
}
