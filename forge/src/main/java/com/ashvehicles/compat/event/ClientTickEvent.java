package com.ashvehicles.compat.event;

import net.minecraftforge.eventbus.api.Event;

/** The NeoForge 1.21.1 shape of the client tick; {@link TickBridge} posts it. */
public abstract class ClientTickEvent extends Event {
    public static class Pre extends ClientTickEvent {
    }

    public static class Post extends ClientTickEvent {
    }
}
