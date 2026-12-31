package com.ashvehicles.compat.net;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;

import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * One SimpleChannel message carries every payload: the payload id, then its codec.
 *
 * <p>Vanilla caps a payload to the client at 1 MiB and the definition sync is larger, so a big one goes
 * deflated and cut into {@link Part} messages (NeoForge does its own splitting).
 *
 * shortcut: nothing is split towards the server, where the cap is 32 KiB; add it if a payload ever nears that.
 */
public final class PayloadRegistrar {
    private record Entry(StreamCodec<? super RegistryFriendlyByteBuf, CustomPacketPayload> codec,
            BiConsumer<CustomPacketPayload, IPayloadContext> handler, LogicalSide receiver) {
    }

    private record Envelope(CustomPacketPayload payload) {
    }

    private record Part(boolean first, boolean last, byte[] data) {
    }

    private static final int PART_BYTES = 1_000_000;
    private static final int MAX_BYTES = 64 * 1024 * 1024;
    /** The parts received so far. One connection delivers them in order, on one thread. */
    private static final ByteArrayOutputStream JOINING = new ByteArrayOutputStream();
    private static final Map<ResourceLocation, Entry> ENTRIES = new HashMap<>();
    static SimpleChannel channel;

    PayloadRegistrar(String version) {
        if (channel != null) {
            return;
        }

        channel = NetworkRegistry.newSimpleChannel(new ResourceLocation("ashvehicles", "main"),
                () -> version, version::equals, version::equals);
        channel.registerMessage(0, Envelope.class,
                (envelope, buf) -> write(envelope.payload(), buf),
                buf -> new Envelope(read(buf)),
                PayloadRegistrar::receive);
        channel.registerMessage(1, Part.class,
                (part, buf) -> {
                    buf.writeBoolean(part.first());
                    buf.writeBoolean(part.last());
                    buf.writeByteArray(part.data());
                },
                buf -> new Part(buf.readBoolean(), buf.readBoolean(), buf.readByteArray(PART_BYTES)),
                PayloadRegistrar::receivePart);
    }

    static Object envelope(CustomPacketPayload payload) {
        return new Envelope(payload);
    }

    /** The messages that carry a payload to a client: one, or its parts when it is over the cap. */
    static List<Object> toClient(CustomPacketPayload payload) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        write(payload, buf);

        if (buf.readableBytes() <= PART_BYTES) {
            buf.release();
            return List.of(new Envelope(payload));
        }

        byte[] bytes = new byte[buf.readableBytes()];
        buf.readBytes(bytes);
        buf.release();
        List<byte[]> pieces = split(bytes, PART_BYTES);
        List<Object> parts = new ArrayList<>();

        for (int i = 0; i < pieces.size(); i++) {
            parts.add(new Part(i == 0, i == pieces.size() - 1, pieces.get(i)));
        }

        return parts;
    }

    public static List<byte[]> split(byte[] bytes, int size) {
        ByteArrayOutputStream deflated = new ByteArrayOutputStream();

        try (DeflaterOutputStream out = new DeflaterOutputStream(deflated)) {
            out.write(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        byte[] all = deflated.toByteArray();
        List<byte[]> pieces = new ArrayList<>();

        for (int at = 0; at < all.length; at += size) {
            pieces.add(Arrays.copyOfRange(all, at, Math.min(all.length, at + size)));
        }

        return pieces;
    }

    public static byte[] inflate(byte[] deflated) {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(deflated))) {
            byte[] bytes = in.readNBytes(MAX_BYTES);

            if (in.read() != -1) {
                throw new DecoderException("Payload over " + MAX_BYTES + " bytes");
            }

            return bytes;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(CustomPacketPayload payload, FriendlyByteBuf buf) {
        ResourceLocation id = payload.type().id();
        buf.writeResourceLocation(id);
        entry(id).codec().encode(new RegistryFriendlyByteBuf(buf), payload);
    }

    private static CustomPacketPayload read(FriendlyByteBuf buf) {
        Entry entry = entry(buf.readResourceLocation());
        return entry.codec().decode(new RegistryFriendlyByteBuf(buf));
    }

    private static void receivePart(Part part, Supplier<NetworkEvent.Context> supplier) {
        supplier.get().setPacketHandled(true);

        // Only a server sends parts.
        if (supplier.get().getDirection().getReceptionSide() != LogicalSide.CLIENT) {
            return;
        }

        if (part.first()) {
            JOINING.reset();
        }

        if (JOINING.size() + part.data().length > MAX_BYTES) {
            throw new DecoderException("Payload over " + MAX_BYTES + " bytes");
        }

        JOINING.writeBytes(part.data());

        if (part.last()) {
            CustomPacketPayload payload = read(new FriendlyByteBuf(Unpooled.wrappedBuffer(inflate(JOINING.toByteArray()))));
            JOINING.reset();
            receive(new Envelope(payload), supplier);
        }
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
