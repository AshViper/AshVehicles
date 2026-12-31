import java.util.List;
import java.util.Optional;

import com.ashvehicles_forge.compat.net.ByteBufCodecs;
import com.ashvehicles_forge.compat.net.PayloadRegistrar;
import com.ashvehicles_forge.compat.net.RegistryFriendlyByteBuf;
import com.ashvehicles_forge.compat.net.StreamCodec;
import com.mojang.serialization.Codec;

import io.netty.buffer.Unpooled;

/** Round trips through the Forge stand-ins for the 1.21.1 codecs: {@code gradlew :forge:netCheck}. */
public final class NetCheck {
    private record Four(int a, String b, List<Float> c, Optional<java.util.UUID> d) {
    }

    private static <V> void same(StreamCodec<? super RegistryFriendlyByteBuf, V> codec, V value) {
        RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer());
        codec.encode(buf, value);
        V back = codec.decode(buf);

        if (!java.util.Objects.equals(value, back) || buf.readableBytes() != 0) {
            throw new AssertionError(value + " came back as " + back + ", " + buf.readableBytes() + " bytes left");
        }
    }

    public static void main(String[] args) {
        StreamCodec<RegistryFriendlyByteBuf, Four> four = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, Four::a,
                ByteBufCodecs.stringUtf8(8), Four::b,
                ByteBufCodecs.FLOAT.apply(ByteBufCodecs.list()), Four::c,
                ByteBufCodecs.optional(ByteBufCodecs.UUID), Four::d,
                Four::new);
        same(four, new Four(-1, "a", List.of(1.5F, -2F), Optional.of(new java.util.UUID(3, 4))));
        same(four, new Four(300, "", List.of(), Optional.empty()));
        same(StreamCodec.unit("x"), "x");
        same(ByteBufCodecs.INT.map(String::valueOf, Integer::parseInt), "42");
        same(ByteBufCodecs.idMapper(i -> Thread.State.values()[i], Thread.State::ordinal), Thread.State.WAITING);
        same(ByteBufCodecs.fromCodec(Codec.STRING.listOf()), List.of("p", "q"));
        byte[] big = new byte[3_000_000];
        new java.util.Random(1).nextBytes(big);
        java.io.ByteArrayOutputStream joined = new java.io.ByteArrayOutputStream();
        PayloadRegistrar.split(big, 1_000_000).forEach(joined::writeBytes);

        if (!java.util.Arrays.equals(big, PayloadRegistrar.inflate(joined.toByteArray()))) {
            throw new AssertionError("split payload came back different");
        }

        System.out.println("net stand-ins ok");
    }
}
