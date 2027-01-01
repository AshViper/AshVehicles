package com.ashvehicles.network;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.renderer.HitMarks;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 機体に弾が当たった場所。クライアントはここに弾痕を描く。
 *
 * @param entity 機体のエンティティ ID
 * @param box 当たった箱の番号
 * @param x 箱自身の3軸で測った、箱の中心からの位置
 * @param face 当たった面の軸（0〜2）。外向きの符号はその軸の座標の符号
 * @param radius 弾痕の半径（ブロック）
 * @param pierced 貫通したか
 */
public record HitMarkPayload(int entity, int box, float x, float y, float z, int face, float radius, boolean pierced)
        implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<HitMarkPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "hit_mark"));

    public static final StreamCodec<FriendlyByteBuf, HitMarkPayload> STREAM_CODEC = StreamCodec.of(
            (buf, mark) -> {
                buf.writeVarInt(mark.entity());
                buf.writeVarInt(mark.box());
                buf.writeFloat(mark.x());
                buf.writeFloat(mark.y());
                buf.writeFloat(mark.z());
                buf.writeByte(mark.face());
                buf.writeFloat(mark.radius());
                buf.writeBoolean(mark.pierced());
            },
            buf -> new HitMarkPayload(buf.readVarInt(), buf.readVarInt(), buf.readFloat(), buf.readFloat(),
                    buf.readFloat(), buf.readByte(), buf.readFloat(), buf.readBoolean()));

    @Override
    public CustomPacketPayload.Type<HitMarkPayload> type() {
        return TYPE;
    }

    public static void handle(HitMarkPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> HitMarks.add(payload));
    }
}
