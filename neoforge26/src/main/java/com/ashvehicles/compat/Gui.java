package com.ashvehicles.compat;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * 1.21.1's text calls on 26.1's extractor. 26.1 takes the alpha byte literally, so a colour written without one,
 * which 1.21.1 drew opaque, would draw nothing.
 */
public final class Gui {
    private static int opaque(int colour) {
        return (colour & 0xFC000000) == 0 ? colour | 0xFF000000 : colour;
    }

    public static void text(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int colour) {
        graphics.text(font, text, x, y, opaque(colour));
    }

    public static void text(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int colour,
            boolean shadow) {
        graphics.text(font, text, x, y, opaque(colour), shadow);
    }

    public static void text(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int colour) {
        graphics.text(font, text, x, y, opaque(colour));
    }

    public static void text(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y, int colour,
            boolean shadow) {
        graphics.text(font, text, x, y, opaque(colour), shadow);
    }

    public static void text(GuiGraphicsExtractor graphics, Font font, FormattedCharSequence text, int x, int y,
            int colour) {
        graphics.text(font, text, x, y, opaque(colour));
    }

    public static void text(GuiGraphicsExtractor graphics, Font font, FormattedCharSequence text, int x, int y,
            int colour, boolean shadow) {
        graphics.text(font, text, x, y, opaque(colour), shadow);
    }

    public static void centeredText(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int colour) {
        graphics.centeredText(font, text, x, y, opaque(colour));
    }

    public static void centeredText(GuiGraphicsExtractor graphics, Font font, Component text, int x, int y,
            int colour) {
        graphics.centeredText(font, text, x, y, opaque(colour));
    }

    private Gui() {
    }
}
