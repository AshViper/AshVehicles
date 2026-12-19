package com.ashvehicles.compat.client;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;

/** NeoForge's layer ids under Forge's names. 1.20.1 draws the experience level with the bar. */
public final class VanillaGuiLayers {
    public static final ResourceLocation ARMOR_LEVEL = VanillaGuiOverlay.ARMOR_LEVEL.id();
    public static final ResourceLocation CHAT = VanillaGuiOverlay.CHAT_PANEL.id();
    public static final ResourceLocation CROSSHAIR = VanillaGuiOverlay.CROSSHAIR.id();
    public static final ResourceLocation EXPERIENCE_BAR = VanillaGuiOverlay.EXPERIENCE_BAR.id();
    // Not an overlay of its own here, but callers list both in one Set, so the ids must differ.
    public static final ResourceLocation EXPERIENCE_LEVEL = new ResourceLocation("ashvehicles", "experience_level");
    public static final ResourceLocation FOOD_LEVEL = VanillaGuiOverlay.FOOD_LEVEL.id();
    public static final ResourceLocation HOTBAR = VanillaGuiOverlay.HOTBAR.id();
    public static final ResourceLocation JUMP_METER = VanillaGuiOverlay.JUMP_BAR.id();
    public static final ResourceLocation PLAYER_HEALTH = VanillaGuiOverlay.PLAYER_HEALTH.id();
    public static final ResourceLocation SELECTED_ITEM_NAME = VanillaGuiOverlay.ITEM_NAME.id();

    private VanillaGuiLayers() {
    }
}
