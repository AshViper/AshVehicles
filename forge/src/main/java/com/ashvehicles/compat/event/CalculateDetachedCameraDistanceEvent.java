package com.ashvehicles.compat.event;

import net.minecraftforge.eventbus.api.Event;

/**
 * Never posted: Forge has no such event, and the mod only used it to zero the vanilla distance before placing
 * the third person camera at an absolute position, which it still does.
 */
public class CalculateDetachedCameraDistanceEvent extends Event {
    public net.minecraft.client.Camera getCamera() {
        return net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera();
    }

    public void setDistance(float distance) {
    }
}
