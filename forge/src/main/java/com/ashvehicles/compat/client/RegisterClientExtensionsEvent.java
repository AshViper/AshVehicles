package com.ashvehicles.compat.client;

import net.minecraft.world.item.Item;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;

/** 1.20.1 asks each item class for these; NeoForge hands them out from one event. */
public class RegisterClientExtensionsEvent extends Event implements IModBusEvent {
    public void registerItem(IClientItemExtensions extensions, Item... items) {
        for (Item item : items) {
            // A field Forge itself adds to Item, so its name is the same in development and in game.
            ObfuscationReflectionHelper.setPrivateValue(Item.class, item, extensions, "renderProperties");
        }
    }
}
