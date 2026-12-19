package com.ashvehicles.compat.event;

import net.minecraft.server.MinecraftServer;
import net.minecraftforge.eventbus.api.Event;

/** The NeoForge 1.21.1 shape of this tick event; {@link TickBridge} posts it. */
public abstract class ServerTickEvent extends Event {
    private final MinecraftServer server;

    protected ServerTickEvent(MinecraftServer server) {
        this.server = server;
    }

    public MinecraftServer getServer() {
        return this.server;
    }

    public static class Pre extends ServerTickEvent {
        public Pre() {
            super(null);
        }

        Pre(MinecraftServer server) {
            super(server);
        }
    }

    public static class Post extends ServerTickEvent {
        public Post() {
            super(null);
        }

        Post(MinecraftServer server) {
            super(server);
        }
    }
}
