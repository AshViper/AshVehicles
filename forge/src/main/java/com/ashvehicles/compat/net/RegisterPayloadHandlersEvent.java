package com.ashvehicles.compat.net;

import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;

/**
 * Posted on the mod bus from common setup. A shared subscriber must say {@code bus = Bus.MOD}: Forge does
 * not route by event type the way NeoForge does, and its game bus drops everything while mods are loading.
 */
public class RegisterPayloadHandlersEvent extends Event implements IModBusEvent {
    public PayloadRegistrar registrar(String version) {
        return new PayloadRegistrar(version);
    }
}
