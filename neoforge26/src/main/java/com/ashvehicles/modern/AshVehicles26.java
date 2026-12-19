package com.ashvehicles.modern;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;

/** The 26.1 side. Nothing is ported yet: it only proves the jar loads. */
public final class AshVehicles26 {
    public AshVehicles26(IEventBus modBus, ModContainer container) {
        LogUtils.getLogger().warn("AshVehicles: the 26.1 port is not done yet, no content is registered");
    }
}
