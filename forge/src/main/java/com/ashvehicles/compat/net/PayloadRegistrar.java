package com.ashvehicles.compat.net;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * One SimpleChannel message carries every payload: the payload id, then its codec.
 *
 * shortcut: no packet splitting (NeoForge does it). Vanilla caps a payload at 1 MiB to the client and
 * 32 KiB to the server; split here if the definition sync ever outgrows that.
 */
public final class PayloadRegistrar {
    private record Entry(StreamCodec<? super RegistryFriendlyByteBuf, CustomPacketPayload> codec,
            BiConsumer<CustomPacketPayload, IPayloadContext> handler, LogicalSide receiver) {
    }

    private record Envelope(CustomPacketPayload payload) {
    }

    private static final Map<ResourceLocation, Entry> ENTRIES = new HashMap<>();
    static SimpleChannel channel;

    PayloadRegistrar(String version) {
        if (channel != null) {
            return;
        }

        channel = NetworkRegistry.newSimpleChannel(new ResourceLocation("ashvehicles", "main"),
                () -> version, version::equals, version::equals);
        channel.registerMessage(0, Envelope.class,
                (envelope, buf) -> {
                    ResourceLocation id = envelope.payload().type().id();
                    buf.writeResourceLocation(id);
                    entry(id).codec().encode(new RegistryFriendlyByteBuf(buf), envelope.payload());
                },
                buf -> {
                    Entry entry = entry(buf.readResourceLocation());
                    return new Envelope(entry.codec().decode(new RegistryFriendlyByteBuf(buf)));
                },
                PayloadRegistrar::receive);
    }

    static Object envelope(CustomPacketPayload payload) {
        return new Envelope(payload);
    }

    private static Entry entry(ResourceLocation id) {
        Entry entry = ENTRIES.get(id);

        if (entry == null) {
            throw new IllegalStateException("Unregistered payload " + id);
        }

        return entry;
    }

    public <T extends CustomPacketPayload> PayloadRegistrar playToServer(CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, IPayloadContext> handler) {
        return add(type, codec, handler, LogicalSide.SERVER);
    }

    public <T extends CustomPacketPayload> PayloadRegistrar playToClient(CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, IPayloadContext> handler) {
        return add(type, codec, handler, LogicalSide.CLIENT);
    }

    // Shared codecs are declared over FriendlyByteBuf or ByteBuf; both accept a RegistryFriendlyByteBuf.
    @SuppressWarnings("unchecked")
    private <T extends CustomPacketPayload> PayloadRegistrar add(CustomPacketPayload.Type<T> type,
            StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, IPayloadContext> handler,
            LogicalSide receiver) {
        ENTRIES.put(type.id(), new Entry((StreamCodec<RegistryFriendlyByteBuf, CustomPacketPayload>) codec,
                (BiConsumer<CustomPacketPayload, IPayloadContext>) handler, receiver));
        return this;
    }

    private static void receive(Envelope envelope, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        Entry entry = entry(envelope.payload().type().id());
        context.setPacketHandled(true);
        LogicalSide side = context.getDirection().getReceptionSide();

        // A client may not send what only the server is meant to send, or the other way round.
        if (side != entry.receiver()) {
            return;
        }

        // NeoForge runs handlers on the main thread by default; the shared handlers count on it.
        context.enqueueWork(() -> {
            Player player = side == LogicalSide.SERVER ? context.getSender() : ClientSide.player();

            if (player == null) {
                return;
            }

            entry.handler().accept(envelope.payload(), new IPayloadContext() {
                @Override
                public Player player() {
                    return player;
                }

                @Override
                public CompletableFuture<Void> enqueueWork(Runnable task) {
                    return context.enqueueWork(task);
                }
            });
        });
    }

    /** Kept apart so a dedicated server never loads Minecraft's client class. */
    private static final class ClientSide {
        static Player player() {
            return Minecraft.getInstance().player;
        }
    }
}
