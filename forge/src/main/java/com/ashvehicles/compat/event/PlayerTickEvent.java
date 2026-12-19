package com.ashvehicles.compat.event;

import net.minecraft.world.entity.player.Player;
import net.minecraftforge.eventbus.api.Event;

/** The NeoForge 1.21.1 shape of this tick event; {@link TickBridge} posts it. */
public abstract class PlayerTickEvent extends Event {
    private final Player entity;

    protected PlayerTickEvent(Player entity) {
        this.entity = entity;
    }

    public Player getEntity() {
        return this.entity;
    }

    public static class Pre extends PlayerTickEvent {
        public Pre() {
            super(null);
        }

        Pre(Player entity) {
            super(entity);
        }
    }

    public static class Post extends PlayerTickEvent {
        public Post() {
            super(null);
        }

        Post(Player entity) {
            super(entity);
        }
    }
}
