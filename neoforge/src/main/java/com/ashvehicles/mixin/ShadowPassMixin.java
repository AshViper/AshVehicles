package com.ashvehicles.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.ashvehicles.client.model.BoneGpu;

/**
 * シェーダーパックは影のためにエンティティをもう一度描く。描画の段のイベントはそこでは届かないので、機体を
 * まとめて描く範囲をここで区切る。
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shadows.ShadowRenderer", remap = false)
public class ShadowPassMixin {
    @Inject(method = {"renderEntities", "renderPlayerEntity"}, at = @At("HEAD"), require = 0, remap = false)
    private void ashvehicles$gather(CallbackInfoReturnable<Integer> callback) {
        BoneGpu.beginShadows();
    }

    @Inject(method = {"renderEntities", "renderPlayerEntity"}, at = @At("RETURN"), require = 0, remap = false)
    private void ashvehicles$draw(CallbackInfoReturnable<Integer> callback) {
        BoneGpu.end();
    }
}
