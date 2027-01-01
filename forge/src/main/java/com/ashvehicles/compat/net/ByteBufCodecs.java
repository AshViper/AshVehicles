package com.ashvehicles.compat.net;

import com.mojang.serialization.JsonOps;
import com.google.gson.JsonParser;
import java.util.zip.GZIPOutputStream;
import java.util.zip.GZIPInputStream;
import java.nio.charset.StandardCharsets;
import java.io.UncheckedIOException;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;

import com.mojang.serialization.Codec;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.FriendlyByteBuf;

/** Forge 1.20.1 stand-in for net.minecraft.network.codec.ByteBufCodecs. Same bytes as 1.21.1 for these. */
public final class ByteBufCodecs {
    public static final StreamCodec<ByteBuf, Integer> VAR_INT =
            StreamCodec.of((buf, v) -> friendly(buf).writeVarInt(v), buf -> friendly(buf).readVarInt());
    public static final StreamCodec<ByteBuf, Integer> INT = StreamCodec.of(ByteBuf::writeInt, ByteBuf::readInt);
    public static final StreamCodec<ByteBuf, Float> FLOAT = StreamCodec.of(ByteBuf::writeFloat, ByteBuf::readFloat);
    public static final StreamCodec<ByteBuf, UUID> UUID =
            StreamCodec.of((buf, v) -> friendly(buf).writeUUID(v), buf -> friendly(buf).readUUID());
    public static final StreamCodec<ByteBuf, String> STRING_UTF8 = stringUtf8(32767);

    private ByteBufCodecs() {
    }

    private static FriendlyByteBuf friendly(ByteBuf buf) {
        return buf instanceof FriendlyByteBuf friendly ? friendly : new FriendlyByteBuf(buf);
    }

    public static StreamCodec<ByteBuf, String> stringUtf8(int max) {
        return StreamCodec.of((buf, v) -> friendly(buf).writeUtf(v, max), buf -> friendly(buf).readUtf(max));
    }

    public static <B extends ByteBuf, V> Function<StreamCodec<B, V>, StreamCodec<B, List<V>>> list() {
        return element -> StreamCodec.of((buf, list) -> {
            friendly(buf).writeVarInt(list.size());
            list.forEach(v -> element.encode(buf, v));
        }, buf -> {
            int count = friendly(buf).readVarInt();
            // A forged count must not allocate ahead of the bytes that back it.
            List<V> list = new ArrayList<>(Math.min(count, 1024));
            for (int i = 0; i < count; i++) {
                list.add(element.decode(buf));
            }
            return list;
        });
    }

    public static <B extends ByteBuf, V> StreamCodec<B, Optional<V>> optional(StreamCodec<? super B, V> element) {
        return StreamCodec.of((buf, v) -> {
            buf.writeBoolean(v.isPresent());
            v.ifPresent(present -> element.encode(buf, present));
        }, buf -> buf.readBoolean() ? Optional.of(element.decode(buf)) : Optional.empty());
    }

    public static <T> StreamCodec<ByteBuf, T> idMapper(IntFunction<T> byId, ToIntFunction<T> id) {
        return VAR_INT.map(byId::apply, id::applyAsInt);
    }

    /**
     * As gzipped JSON: 1.20.1 caps a string at 32767 characters and a payload at 1 MiB, and one aircraft
     * definition alone is past the first.
     * shortcut: the bundled definitions come to about half the payload cap; split the packet when content packs
     * push it over.
     */
    public static <T> StreamCodec<ByteBuf, T> fromCodec(Codec<T> codec) {
        return StreamCodec.of((buf, v) -> friendly(buf).writeByteArray(pack(codec.encodeStart(JsonOps.INSTANCE, v)
                .getOrThrow(false, message -> {
                }).toString())), buf -> codec.parse(JsonOps.INSTANCE,
                        JsonParser.parseString(unpack(friendly(buf).readByteArray())))
                        .getOrThrow(false, message -> {
                        }));
    }

    /** The JSON path above has no NBT limit to lift. */
    public static <T> StreamCodec<ByteBuf, T> fromCodecTrusted(Codec<T> codec) {
        return fromCodec(codec);
    }

    private static byte[] pack(String text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try (GZIPOutputStream out = new GZIPOutputStream(bytes)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        return bytes.toByteArray();
    }

    private static String unpack(byte[] packed) {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(packed))) {
            // Bounded, so a forged packet cannot inflate without end.
            return new String(in.readNBytes(16 * 1024 * 1024), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
