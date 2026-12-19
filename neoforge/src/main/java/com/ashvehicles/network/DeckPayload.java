package com.ashvehicles.network;

import java.util.Optional;
import java.util.UUID;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;

import org.joml.Vector3f;

import net.minecraft.core.UUIDUtil;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 運転しているクライアントが、機体がどの構造物（Sable）の甲板のどこに立っているかを知らせる。
 *
 * <p>機体の位置そのものは移動パケットが世界座標で運ぶが、動いている甲板の上ではそれだと側ごとにずれる
 * （クライアントの構造物は補間のぶん遅れて見えている）。甲板からの相対位置を別に送り、サーバーは自分の
 * 構造物の姿勢でそれを置き直す。{@code compat.sable.ShipDeck} 参照。
 *
 * <p>受け付けるのは、その機体を今運転している者からだけ。
 */
public record DeckPayload(int vehicle, Optional<UUID> deck, Vector3f at, float yaw) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<DeckPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "deck"));

    public static final StreamCodec<FriendlyByteBuf, DeckPayload> STREAM_CODEC = StreamCodec.of(
            (buf, payload) -> {
                buf.writeVarInt(payload.vehicle());
                ByteBufCodecs.optional(UUIDUtil.STREAM_CODEC).encode(buf, payload.deck());
                buf.writeVector3f(payload.at());
                buf.writeFloat(payload.yaw());
            },
            buf -> new DeckPayload(buf.readVarInt(), ByteBufCodecs.optional(UUIDUtil.STREAM_CODEC).decode(buf),
                    buf.readVector3f(), buf.readFloat()));

    @Override
    public CustomPacketPayload.Type<DeckPayload> type() {
        return TYPE;
    }

    public static void handle(DeckPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            Entity entity = context.player().level().getEntity(payload.vehicle());

            if (entity instanceof VehicleEntityBase machine
                    && machine.getControllingPassenger() == context.player()
                    && Float.isFinite(payload.yaw())
                    && payload.at().isFinite()) {
                machine.setDeck(payload.deck().orElse(null), payload.at(), payload.yaw());
            }
        });
    }
}
