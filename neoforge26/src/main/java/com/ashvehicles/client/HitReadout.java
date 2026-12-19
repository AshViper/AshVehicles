package com.ashvehicles.client;

import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** shortcut: stands in for the NeoForge 1.21.1 class of this name on 26.1 until that is ported; delete it then. */
public final class HitReadout {
    public static void report(int struck, Identifier id, int box, Vec3 within, Vec3 approach, float traverse, float gunPitch,
            float damage, boolean bounced, boolean held, boolean killed) {
        
    }

    public static void draw(net.minecraft.client.gui.GuiGraphicsExtractor graphics, net.minecraft.client.gui.Font font) {
    }

    public static String nameOf(Identifier id) {
        return net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getValue(id).getDescription().getString();
    }
}
