package com.ashvehicles.network;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.LaserBeams;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 光線1本。サーバーが引いた線の両端を、見える距離にいる者へ（{@code weapon.LaserFire}）。
 *
 * <p><b>根元は機体に、先は当たった物に貼り付けて送る。</b>光線は数 tick 見えているが、その間に戦闘機は1tickに
 * 10ブロック進む。ワールドの座標で送れば、光線は機体の後ろに置き去りにされて見える。だから根元は機体座標
 * （{@code local}）で送ってクライアントが補間した姿勢で毎フレーム置き直し、先は当たった物の位置からの差
 * （{@code end}）で送って同じように追わせる。機体が見えない者（描画距離の外）には {@code start} がある。
 *
 * @param shooter 撃った機体のエンティティ ID
 * @param local 砲口の機体座標
 * @param start 撃った瞬間の砲口のワールド座標
 * @param follow 先を貼り付ける物のエンティティ ID。無ければ −1 で、{@code end} はワールド座標
 * @param end 先。{@code follow} があればその位置からの差、無ければワールド座標
 * @param colour 光の色（{@code RRGGBB}）
 * @param width 太さ（ブロック）
 * @param linger 見えている長さ（tick）
 * @param impact 先が何かに当たっているか。当たっていれば先に光の玉を描く
 */
public record LaserBeamPayload(int shooter, Vec3 local, Vec3 start, int follow, Vec3 end, int colour, float width,
        int linger, boolean impact) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<LaserBeamPayload> TYPE = new CustomPacketPayload.Type<>(
            ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "laser_beam"));

    public static final StreamCodec<FriendlyByteBuf, LaserBeamPayload> STREAM_CODEC = StreamCodec.of(
            (buffer, payload) -> {
                buffer.writeVarInt(payload.shooter);
                buffer.writeFloat((float) payload.local.x);
                buffer.writeFloat((float) payload.local.y);
                buffer.writeFloat((float) payload.local.z);
                buffer.writeVec3(payload.start);
                buffer.writeVarInt(payload.follow + 1);
                buffer.writeVec3(payload.end);
                buffer.writeInt(payload.colour);
                buffer.writeFloat(payload.width);
                buffer.writeVarInt(payload.linger);
                buffer.writeBoolean(payload.impact);
            },
            buffer -> new LaserBeamPayload(buffer.readVarInt(),
                    new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat()),
                    buffer.readVec3(), buffer.readVarInt() - 1, buffer.readVec3(), buffer.readInt(),
                    buffer.readFloat(), buffer.readVarInt(), buffer.readBoolean()));

    @Override
    public CustomPacketPayload.Type<LaserBeamPayload> type() {
        return TYPE;
    }

    public static void handle(LaserBeamPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> LaserBeams.add(payload));
    }
}
