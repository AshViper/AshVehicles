package com.ashvehicles.compat.chunk;

import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;

/** Forge needs no registration; the event exists so the shared handlers have something to take. */
public class RegisterTicketControllersEvent extends Event implements IModBusEvent {
    public void register(TicketController controller) {
    }
}
