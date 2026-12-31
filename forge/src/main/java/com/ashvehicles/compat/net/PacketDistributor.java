package com.ashvehicles.compat.net;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/** The NeoForge static senders, on top of the one channel. */
public final class PacketDistributor {
    private PacketDistributor() {
    }

    public static void sendToServer(CustomPacketPayload payload) {
        PayloadRegistrar.channel.sendToServer(PayloadRegistrar.envelope(payload));
    }

    public static void sendToPlayer(ServerPlayer player, CustomPacketPayload payload) {
        send(net.minecraftforge.network.PacketDistributor.PLAYER.with(() -> player), payload);
    }

    public static void sendToPlayersTrackingEntity(Entity entity, CustomPacketPayload payload) {
        send(net.minecraftforge.network.PacketDistributor.TRACKING_ENTITY.with(() -> entity), payload);
    }

    public static void sendToPlayersInDimension(ServerLevel level, CustomPacketPayload payload) {
        send(net.minecraftforge.network.PacketDistributor.DIMENSION.with(level::dimension), payload);
    }

    private static void send(net.minecraftforge.network.PacketDistributor.PacketTarget target,
            CustomPacketPayload payload) {
        PayloadRegistrar.toClient(payload).forEach(message -> PayloadRegistrar.channel.send(target, message));
    }
}
