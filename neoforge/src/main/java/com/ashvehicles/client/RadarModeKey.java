package com.ashvehicles.client;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.network.RadarModePayload;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * レーダーの走査を回すキー（{@link ModKeyMappings#RADAR_MODE}）。押されたと伝えるだけで、何に変わったかは
 * 次の走査結果（{@link RadarReadout#mode}）が持って帰ってくる。
 *
 * <p>送るのはレーダーを積んだ機体を自分が操っている時だけ。後席や砲手の押下は送らない——サーバーも
 * 同じ条件で捨てる（{@link RadarModePayload}）。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class RadarModeKey {
    private RadarModeKey() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        int presses = 0;

        while (ModKeyMappings.RADAR_MODE.consumeClick()) {
            presses++;
        }

        if (presses == 0 || minecraft.player == null || minecraft.screen != null
                || !(minecraft.player.getVehicle() instanceof VehicleEntityBase machine)
                || machine.getAviator() != minecraft.player || !machine.radar().fitted()) {
            return;
        }

        for (int i = 0; i < presses; i++) {
            PacketDistributor.sendToServer(RadarModePayload.INSTANCE);
        }
    }
}
