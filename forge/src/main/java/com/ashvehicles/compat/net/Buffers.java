package com.ashvehicles.compat.net;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;

/** FriendlyByteBuf methods 1.21.1 has and 1.20.1 lacks; rewrites.txt points the call sites here. */
public final class Buffers {
    private Buffers() {
    }

    public static void writeVec3(FriendlyByteBuf buf, Vec3 value) {
        buf.writeDouble(value.x);
        buf.writeDouble(value.y);
        buf.writeDouble(value.z);
    }

    public static Vec3 readVec3(FriendlyByteBuf buf) {
        return new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
    }
}
