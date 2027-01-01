package com.ashvehicles.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.ashvehicles.client.renderer.BoneBatches;

/** A shader pack draws the entities once more for its shadow map; no stage event marks that pass. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shadows.ShadowRenderer", remap = false)
public class ShadowPassMixin26 {
    @Inject(method = "renderEntities", at = @At("HEAD"), require = 0, remap = false)
    private void ashvehicles$gather(CallbackInfoReturnable<Integer> callback) {
        BoneBatches.begin(true);
    }

    @Inject(method = "renderEntities", at = @At("RETURN"), require = 0, remap = false)
    private void ashvehicles$draw(CallbackInfoReturnable<Integer> callback) {
        BoneBatches.end();
    }
}
