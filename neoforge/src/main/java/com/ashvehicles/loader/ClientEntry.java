package com.ashvehicles.loader;

import com.ashvehicles.AshVehiclesClient;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/** {@link Entry} for the client. */
@Mod(value = "ashvehicles", dist = Dist.CLIENT)
public final class ClientEntry {
    public ClientEntry(ModContainer container) {
        if (!Game.MODERN) {
            new AshVehiclesClient(container);
        }
    }
}
