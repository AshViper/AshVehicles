package com.ashvehicles.compat.client;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;

/** NeoForge's layer registration over Forge's overlays; {@link ClientBridge} posts it. */
public class RegisterGuiLayersEvent extends Event implements IModBusEvent {
    private final RegisterGuiOverlaysEvent forge;

    public RegisterGuiLayersEvent() {
        this(null);
    }

    RegisterGuiLayersEvent(RegisterGuiOverlaysEvent forge) {
        this.forge = forge;
    }

    // Forge takes only the path and adds the namespace of the mod whose event is running.
    private static IGuiOverlay overlay(LayeredDraw.Layer layer) {
        return (gui, graphics, partialTick, width, height) -> layer.render(graphics, paused -> partialTick);
    }

    public void registerAbove(ResourceLocation other, ResourceLocation id, LayeredDraw.Layer layer) {
        this.forge.registerAbove(other, id.getPath(), overlay(layer));
    }

    public void registerAboveAll(ResourceLocation id, LayeredDraw.Layer layer) {
        this.forge.registerAboveAll(id.getPath(), overlay(layer));
    }

    public void registerBelowAll(ResourceLocation id, LayeredDraw.Layer layer) {
        this.forge.registerBelowAll(id.getPath(), overlay(layer));
    }
}
