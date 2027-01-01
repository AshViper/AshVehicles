package com.ashvehicles.mixin;

import java.nio.channels.FileChannel;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

/**
 * Sable は保存のたびに、開いているサブレベルのファイル全部を（中身が変わっていなくても）fsync する。
 * 飛び回ったワールドは空のファイルが200を超え、遅いドライブではサーバースレッドが10秒以上止まる（2027-01-01 の JFR で16秒）。
 * 書いたファイルだけを fsync させる。Sable が無ければ何もしない。
 */
@Pseudo
@Mixin(targets = "dev.ryanhcode.sable.sublevel.storage.region.SubLevelStorageFile", remap = false)
public class SableStorageFlushMixin {
    @Unique
    private boolean ashvehicles$unflushed;

    /** 書き込みも消去も、最後は必ずヘッダを書き直す。 */
    @Inject(method = "writeHeader", at = @At("HEAD"))
    private void ashvehicles$markWritten(CallbackInfo callback) {
        this.ashvehicles$unflushed = true;
    }

    @WrapOperation(method = {"flush", "close"},
            at = @At(value = "INVOKE", target = "Ljava/nio/channels/FileChannel;force(Z)V"))
    private void ashvehicles$forceOnlyWhenWritten(FileChannel file, boolean metaData, Operation<Void> original) {
        if (this.ashvehicles$unflushed) {
            original.call(file, metaData);
            this.ashvehicles$unflushed = false;
        }
    }
}
