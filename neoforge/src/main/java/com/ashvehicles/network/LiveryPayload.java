package com.ashvehicles.network;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.AircraftEntity;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 塗装の一覧（{@code client/screen/LiveryScreen}）で選んだ塗装を、その航空機に置く。
 *
 * <p>サーバーが確かめるのは、送った本人が機体のそばにいる（または乗っている）ことと、名前の形だけ。名前の絵が
 * 実在するかは確かめられない——絵はクライアントのリソースだからで、持っていないクライアントには標準の絵で
 * 見える（{@code client/Liveries}）。
 */
public record LiveryPayload(int aircraft, String livery) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<LiveryPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "livery"));

    public static final StreamCodec<FriendlyByteBuf, LiveryPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LiveryPayload::aircraft,
            ByteBufCodecs.stringUtf8(64), LiveryPayload::livery,
            LiveryPayload::new);

    /** 機体の外板からどこまで離れて塗れるか（ブロック）。染料のクリックが届く距離より少し広い。 */
    private static final double REACH = 8.0;

    @Override
    public CustomPacketPayload.Type<LiveryPayload> type() {
        return TYPE;
    }

    public static void handle(LiveryPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)
                    || !(player.level().getEntity(payload.aircraft()) instanceof AircraftEntity aircraft)
                    || aircraft.isWrecked() || !AircraftEntity.isLiveryName(payload.livery())) {
                return;
            }

            // 箱の中心ではなく箱そのものから測る。大きな機体の翼端を叩いた者は、中心から 30 ブロック離れている。
            boolean near = player.getVehicle() == aircraft
                    || aircraft.getBoundingBoxForCulling().inflate(REACH).contains(player.getEyePosition());

            if (!near || payload.livery().equals(aircraft.getLivery())) {
                return;
            }

            aircraft.setLivery(payload.livery());
            aircraft.level().playSound(null, aircraft.getX(), aircraft.getY(), aircraft.getZ(),
                    SoundEvents.DYE_USE, SoundSource.PLAYERS, 1.0F, 1.0F);
        });
    }
}
