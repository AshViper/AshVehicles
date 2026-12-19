package com.ashvehicles.network;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * レーダーの走査を次へ回すキーが押された（OFF → RWS → TWS）。{@code sensor/Sensors#cycleMode}。
 *
 * <p>{@link DamageControlPayload} と同じく何も名指ししない。回せるのはレーダーの報告を受けている1人——
 * 送信者が操っている機体——だけで、後席や砲手が回してもパイロットのスコープが勝手に消えることは無い。
 */
public record RadarModePayload() implements CustomPacketPayload {
    public static final RadarModePayload INSTANCE = new RadarModePayload();

    public static final CustomPacketPayload.Type<RadarModePayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "radar_mode"));

    public static final StreamCodec<FriendlyByteBuf, RadarModePayload> STREAM_CODEC = StreamCodec.unit(INSTANCE);

    @Override
    public CustomPacketPayload.Type<RadarModePayload> type() {
        return TYPE;
    }

    public static void handle(RadarModePayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player().getVehicle() instanceof VehicleEntityBase machine
                    && machine.getAviator() == context.player()) {
                machine.getSensors().cycleMode();
            }
        });
    }
}
