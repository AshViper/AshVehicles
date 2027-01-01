package com.ashvehicles.loader;

import java.util.List;
import java.util.Set;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Lists the 26.1 mixins only on 26.1. They are named here and not in ashvehicles26.mixins.json so that an older game
 * never even reads their Java 25 class files.
 */
public final class ModernOnly implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    /** FMLEnvironment.getDist() is 26.1's; this class is compiled against 1.21.1, so it is asked by name. */
    private static boolean client() {
        try {
            return "CLIENT".equals(String.valueOf(Class.forName("net.neoforged.fml.loading.FMLEnvironment")
                    .getMethod("getDist").invoke(null)));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        if (!Game.MODERN) {
            return null;
        }

        // A dedicated server has no camera to mix into.
        return client() ? List.of("EntityTrackingMixin", "PartSearchMixin26", "PartRemovalMixin26", "CameraMixin26",
                "ShadowPassMixin26")
                : List.of("EntityTrackingMixin", "PartSearchMixin26");
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
