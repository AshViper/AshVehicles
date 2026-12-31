package com.ashvehicles.compat.client;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoader;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid = "ashvehicles", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientBridge {
    private ClientBridge() {
    }

    @SubscribeEvent
    public static void overlays(RegisterGuiOverlaysEvent event) {
        ModLoader.get().postEvent(new RegisterGuiLayersEvent(event));
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ModLoader.get().postEvent(new RegisterMenuScreensEvent());
            ModLoader.get().postEvent(new RegisterClientExtensionsEvent());
        });
    }
}
