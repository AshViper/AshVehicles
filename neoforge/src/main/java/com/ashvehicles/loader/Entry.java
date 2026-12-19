package com.ashvehicles.loader;

import com.ashvehicles.AshVehicles;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/** NeoForge's only way in: 1.21.1 and 26.1 scan the same jar, so this alone carries {@code @Mod}. */
@Mod("ashvehicles")
public final class Entry {
    public Entry(IEventBus modBus, ModContainer container) throws ReflectiveOperationException {
        if (Game.MODERN) {
            Class.forName("com.ashvehicles26.modern.AshVehicles26").getConstructor(IEventBus.class, ModContainer.class)
                    .newInstance(modBus, container);
        } else {
            new AshVehicles(modBus, container);
        }
    }
}
