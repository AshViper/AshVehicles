package com.ashvehicles.network;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.sensor.Spotting;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 照準の先に見付けた敵を知らせたい、という要求。名指しするのはエンティティ ID だけで、敵か・見えているか・届くかは
 * サーバーが確かめる（{@link Spotting#spot}）。
 */
public record SpotPayload(int target) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<SpotPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "spot"));

    public static final StreamCodec<FriendlyByteBuf, SpotPayload> STREAM_CODEC =
            ByteBufCodecs.VAR_INT.<FriendlyByteBuf>cast().map(SpotPayload::new, SpotPayload::target);

    @Override
    public CustomPacketPayload.Type<SpotPayload> type() {
        return TYPE;
    }

    public static void handle(SpotPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) {
                Spotting.spot(player, payload.target());
            }
        });
    }
}
