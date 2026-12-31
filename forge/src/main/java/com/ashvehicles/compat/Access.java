package com.ashvehicles.compat;

import java.lang.reflect.Method;

import net.minecraft.client.Camera;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.ForgeEventFactory;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

/** Things 1.20.1 keeps to itself that 1.21.1 (or NeoForge's access transformer) hands out. */
public final class Access {
    private static Method setPosition;

    private Access() {
    }

    public static void setPosition(Camera camera, Vec3 position) {
        try {
            if (setPosition == null) {
                // SRG name of Camera.setPosition(Vec3).
                setPosition = ObfuscationReflectionHelper.findMethod(Camera.class, "m_90581_", Vec3.class);
            }

            setPosition.invoke(camera, position);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** PostChain.setUniform, which 1.20.1 does not have: every pass gets the value. */
    public static void setUniform(net.minecraft.client.renderer.PostChain chain, String name, float value) {
        java.util.List<net.minecraft.client.renderer.PostPass> passes =
                ObfuscationReflectionHelper.getPrivateValue(net.minecraft.client.renderer.PostChain.class, chain,
                        "f_110009_");

        for (net.minecraft.client.renderer.PostPass pass : passes) {
            pass.getEffect().safeGetUniform(name).set(value);
        }
    }

    public static DamageSource damageSource(Level level, ResourceKey<DamageType> type, Entity attacker) {
        return new DamageSource(level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(type),
                attacker);
    }

    /**
     * An explosion the mod draws and sounds itself: 1.20.1 cannot be told which particle and sound to use, so
     * the vanilla packet that would add its own is not sent.
     */
    public static void explodeSilently(Level level, Entity source, double x, double y, double z, float power,
            boolean fire, Level.ExplosionInteraction interaction) {
        Explosion.BlockInteraction blocks = switch (interaction) {
            case NONE -> Explosion.BlockInteraction.KEEP;
            case TNT -> Explosion.BlockInteraction.DESTROY_WITH_DECAY;
            default -> Explosion.BlockInteraction.DESTROY;
        };
        Explosion explosion = new Explosion(level, source, null, null, x, y, z, power, fire, blocks);

        if (ForgeEventFactory.onExplosionStart(level, explosion)) {
            return;
        }

        explosion.explode();
        explosion.finalizeExplosion(false);

        for (Player player : explosion.getHitPlayers().keySet()) {
            player.hurtMarked = true;
        }
    }
}
