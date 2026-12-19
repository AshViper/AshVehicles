package com.ashvehicles.client.particle;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

/**
 * shortcut: stands in for the NeoForge 1.21.1 class on 26.1: far particles are not pulled inside the view distance
 * nor fogged by hand. Delete it once GhostRenderDispatcher is ported, which the real one needs.
 */
public final class ParticleReach {
    public static void open() {
    }

    public static float fog(double dx, double dz, double away) {
        return 0.0F;
    }

    public static double pull(double away) {
        return 1.0;
    }

    public static Vec3 eye() {
        return Minecraft.getInstance().gameRenderer.getMainCamera().position();
    }

    private ParticleReach() {
    }
}
