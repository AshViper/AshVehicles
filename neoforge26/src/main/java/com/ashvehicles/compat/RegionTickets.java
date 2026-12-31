package com.ashvehicles.compat;

import java.util.Comparator;

import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * 1.21.1's region tickets on 26.1, where a ticket type is a registry entry and carries no key value.
 *
 * <p>shortcut: every class holding one must be initialised before the registry event; the 26.1 entry point
 * has to touch them (and register {@link #TYPES}) when the loaders are wired up.
 */
public final class RegionTickets<T> {
    public static final DeferredRegister<TicketType> TYPES =
            DeferredRegister.create(Registries.TICKET_TYPE, "ashvehicles");

    private final DeferredHolder<TicketType, TicketType> type;

    private RegionTickets(DeferredHolder<TicketType, TicketType> type) {
        this.type = type;
    }

    /** The comparator ordered the old key values; 26.1 has none. A timeout of 0 never expires. */
    public static <T> RegionTickets<T> create(String name, Comparator<T> order, int timeout) {
        int flags = TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE;

        return new RegionTickets<>(TYPES.register(name.substring(name.indexOf(':') + 1),
                () -> new TicketType(timeout, flags)));
    }

    public static <T> RegionTickets<T> create(String name, Comparator<T> order) {
        return create(name, order, 0);
    }

    public void add(ServerChunkCache chunks, ChunkPos pos, int radius) {
        chunks.addTicketWithRadius(type.get(), pos, radius);
    }

    public void remove(ServerChunkCache chunks, ChunkPos pos, int radius) {
        chunks.removeTicketWithRadius(type.get(), pos, radius);
    }
}
