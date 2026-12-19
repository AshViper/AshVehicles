package com.ashvehicles.compat.event;

import net.minecraftforge.eventbus.api.Event;

/** Posted by {@link TickBridge} at the start of each frame. */
public abstract class RenderFrameEvent extends Event {
    private final float partialTick;

    protected RenderFrameEvent(float partialTick) {
        this.partialTick = partialTick;
    }

    public float getPartialTick() {
        return this.partialTick;
    }

    public static class Pre extends RenderFrameEvent {
        public Pre() {
            this(0.0F);
        }

        public Pre(float partialTick) {
            super(partialTick);
        }
    }
}
