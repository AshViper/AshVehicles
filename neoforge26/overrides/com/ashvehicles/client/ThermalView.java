package com.ashvehicles.client;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.compat.EventBusSubscriber;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 26.1's version of the gun camera's sensor picture (1.21.1's ThermalView has the reasons). A post effect's
 * uniforms are fixed here, so each polarity is its own effect.
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class ThermalView {
    private static final Identifier WHITE = Identifier.fromNamespaceAndPath(AshVehicles.MODID, "thermal_white");
    private static final Identifier BLACK = Identifier.fromNamespaceAndPath(AshVehicles.MODID, "thermal_black");

    private static boolean whiteHot = true;

    private ThermalView() {
    }

    public static boolean isWhiteHot() {
        return whiteHot;
    }

    public static boolean isShowing() {
        Identifier current = Minecraft.getInstance().gameRenderer.currentPostEffect();

        return WHITE.equals(current) || BLACK.equals(current);
    }

    public static void togglePolarity() {
        whiteHot = !whiteHot;

        if (isShowing()) {
            Minecraft.getInstance().gameRenderer.setPostEffect(whiteHot ? WHITE : BLACK);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean wanted = GunnerDisplay.manned(minecraft) != com.ashvehicles.weapon.GunStations.NONE;

        // Looked at again every tick: a change of camera puts the game's own effect back over this one.
        if (wanted == isShowing()) {
            return;
        }

        if (wanted) {
            minecraft.gameRenderer.setPostEffect(whiteHot ? WHITE : BLACK);
            return;
        }

        minecraft.gameRenderer.clearPostEffect();
        minecraft.gameRenderer.checkEntityPostEffect(minecraft.getCameraEntity());
    }
}
