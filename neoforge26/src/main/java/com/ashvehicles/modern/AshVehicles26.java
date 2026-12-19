package com.ashvehicles.modern;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.compat.RegionTickets;
import com.ashvehicles.compat.Serializers;
import com.ashvehicles.registry.ModRecipes;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;

/** The 26.1 side: what 26.1 needs on top, then the shared mod. The client side is AshVehicles26Client. */
public final class AshVehicles26 {
    public AshVehicles26(IEventBus modBus, ModContainer container) throws ReflectiveOperationException {
        // Their ticket types have to exist before the registry event. Named by class so that the build's
        // package move applies: these are the files that call RegionTickets.create.
        for (Class<?> holder : new Class<?>[] {com.ashvehicles.ai.BotChunkLoader.class, com.ashvehicles.entity.AircraftChunkLoader.class, com.ashvehicles.entity.PlayerChunkAnchor.class, com.ashvehicles.entity.TargetDroneChunkLoader.class, com.ashvehicles.match.MatchAnchors.class, com.ashvehicles.weapon.BombChunkLoader.class, com.ashvehicles.weapon.ProjectileChunkLoader.class}) {
            Class.forName(holder.getName(), true, holder.getClassLoader());
        }

        RegionTickets.TYPES.register(modBus);
        Serializers.TYPES.register(modBus);
        new AshVehicles(modBus, container);
        if (FMLEnvironment.getDist().isClient()) {
            AshVehicles26Client.init(modBus, container);
        }

        NeoForge.EVENT_BUS.addListener((OnDatapackSyncEvent event) ->
                event.sendRecipes(ModRecipes.VEHICLE_CRAFTING_TYPE.get()));

        // The recipes rewritten for 26.1 (build.gradle, recipes261), above the ones 1.21.1 reads.
        modBus.addListener((AddPackFindersEvent event) -> event.addPackFinders(
                Identifier.fromNamespaceAndPath("ashvehicles", "data_261"), PackType.SERVER_DATA,
                Component.literal("AshVehicles 26.1"), PackSource.BUILT_IN, true, Pack.Position.TOP));
    }
}
