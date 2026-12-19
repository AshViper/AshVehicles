package com.ashvehicles.forge;

import java.util.List;
import java.util.Set;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/** NeoForge also reads the MixinConfigs of the shared jar, so the Forge mixins switch themselves off there. */
public final class ForgeOnlyMixins implements IMixinConfigPlugin {
    private final boolean onForge =
            ForgeOnlyMixins.class.getClassLoader().getResource("net/neoforged/neoforge/common/NeoForge.class") == null;

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return this.onForge;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName,
            IMixinInfo mixinInfo) {
    }
}
