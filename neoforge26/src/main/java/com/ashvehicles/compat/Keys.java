package com.ashvehicles.compat;

import net.minecraft.world.entity.player.Input;

/** 26.1 keeps the pressed keys in a record, so changing one means making another. */
public final class Keys {
    public static Input shift(Input keys, boolean down) {
        return new Input(keys.forward(), keys.backward(), keys.left(), keys.right(), keys.jump(), down, keys.sprint());
    }

    private Keys() {
    }
}
