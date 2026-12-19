package com.ashvehicles.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.ashvehicles.entity.VehicleEntityBase;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.level.Level;

/** As the NeoForge mixin, with a plain redirect: Forge 1.20.1 ships no MixinExtras. */
@Mixin(LocalPlayer.class)
public abstract class PilotChunkGateMixin {
    @SuppressWarnings("deprecation")
    @Redirect(method = "tick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;hasChunkAt(II)Z"))
    private boolean ashvehicles$keepReportingPastTheChunks(Level level, int x, int z) {
        LocalPlayer player = (LocalPlayer) (Object) this;
        return player.getRootVehicle() instanceof VehicleEntityBase || level.hasChunkAt(x, z);
    }
}
