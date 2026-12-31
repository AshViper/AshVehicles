package com.ashvehicles.compat.chunk;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.common.world.ForgeChunkManager;

/** NeoForge's ticket controller over Forge's chunk manager. Entity tickets are per mod, not per controller. */
public class TicketController {
    public TicketController(ResourceLocation id) {
    }

    public boolean forceChunk(ServerLevel level, Entity owner, int x, int z, boolean add, boolean ticking) {
        return ForgeChunkManager.forceChunk(level, "ashvehicles", owner, x, z, add, ticking);
    }
}
