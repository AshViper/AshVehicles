package com.ashvehicles.forge;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.AshVehiclesClient;
import com.ashvehicles.compat.EventSubscribers;
import com.ashvehicles.compat.net.RegisterPayloadHandlersEvent;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

/** Forge 1.20.1 entry point. Only common/ is wired up so far; vehicles are not ported yet. */
@Mod("ashvehicles")
public class AshVehiclesForge {
    public AshVehiclesForge() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        EventSubscribers.register("ashvehicles", modBus);
        modBus.addListener((FMLCommonSetupEvent setup) ->
                setup.enqueueWork(() -> modBus.post(new RegisterPayloadHandlersEvent())));
        ModContainer container = ModLoadingContext.get().getActiveContainer();
        new AshVehicles(modBus, container);

        if (FMLEnvironment.dist == Dist.CLIENT) {
            new AshVehiclesClient(container);
        }

    }
}
