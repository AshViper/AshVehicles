package com.ashvehicles.mixin;

import java.util.Collection;
import java.util.HashSet;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * The client keeps every part in one list and, when a machine leaves, compares each of them with each of the
 * machine's own. With a hundred ships that is 240,000 times 7,000 and the game hangs; a set asks once per part.
 */
@Mixin(targets = "net.minecraft.client.multiplayer.ClientLevel$EntityCallbacks")
public abstract class PartRemovalMixin26 {
    @ModifyArg(method = "onTrackingEnd(Lnet/minecraft/world/entity/Entity;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;removeAll(Ljava/util/Collection;)Z"))
    private Collection<?> ashvehicles$lookUpInASet(Collection<?> parts) {
        return new HashSet<>(parts);
    }
}
