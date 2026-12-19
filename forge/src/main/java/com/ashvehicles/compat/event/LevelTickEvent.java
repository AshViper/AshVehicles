package com.ashvehicles.compat.event;

import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.Event;

/** The NeoForge 1.21.1 shape of this tick event; {@link TickBridge} posts it. */
public abstract class LevelTickEvent extends Event {
    private final Level level;

    protected LevelTickEvent(Level level) {
        this.level = level;
    }

    public Level getLevel() {
        return this.level;
    }

    public static class Pre extends LevelTickEvent {
        public Pre() {
            super(null);
        }

        Pre(Level level) {
            super(level);
        }
    }

    public static class Post extends LevelTickEvent {
        public Post() {
            super(null);
        }

        Post(Level level) {
            super(level);
        }
    }
}
