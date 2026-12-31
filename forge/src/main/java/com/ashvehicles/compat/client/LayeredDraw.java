package com.ashvehicles.compat.client;

import net.minecraft.client.gui.GuiGraphics;

public interface LayeredDraw {
    interface Layer {
        void render(GuiGraphics graphics, DeltaTracker delta);
    }
}
