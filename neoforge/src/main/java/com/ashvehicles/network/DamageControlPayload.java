package com.ashvehicles.network;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * ダメージコントロールのキーが押された。消火か修理か取り消しかはサーバーが機体の状態から決める
 * （{@code entity/DamageControl}）。
 *
 * <p>{@link SwitchSeatPayload} と同じく何も名指ししない。直すのは送信者が乗っている機体だけで、どの席の乗員でも押せる。
 */
public record DamageControlPayload() implements CustomPacketPayload {
    public static final DamageControlPayload INSTANCE = new DamageControlPayload();

    public static final CustomPacketPayload.Type<DamageControlPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "damage_control"));

    public static final StreamCodec<FriendlyByteBuf, DamageControlPayload> STREAM_CODEC = StreamCodec.unit(INSTANCE);

    @Override
    public CustomPacketPayload.Type<DamageControlPayload> type() {
        return TYPE;
    }

    public static void handle(DamageControlPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player().getVehicle() instanceof VehicleEntityBase machine) {
                machine.requestDamageControl(context.player());
            }
        });
    }
}
