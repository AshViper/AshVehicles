package com.ashvehicles.network;

import java.util.ArrayList;
import java.util.List;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.SpotMarks;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 自陣が今スポットしている敵の一覧。陣営の全員へ、変わったときと半秒ごとに送る（{@code sensor/Spotting}）。
 *
 * <p>位置も載せる。スポットされる敵は遠いことが多く、受け手のクライアントにそのエンティティが居ないことがある
 * （追跡範囲の外）。居れば描くのはエンティティの補間位置で、居なければここの位置。
 *
 * @param marks 一覧。空なら全部消える
 * @param fresh 新しくスポットされた敵がいる（受け手が通知音を鳴らす）
 */
public record SpotMarksPayload(List<Mark> marks, boolean fresh) implements CustomPacketPayload {
    /** スポット1件。{@code ticks} は消えるまでの残り。 */
    public record Mark(int entity, Vec3 at, int ticks, String name) {
    }

    public static final CustomPacketPayload.Type<SpotMarksPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "spot_marks"));

    public static final StreamCodec<FriendlyByteBuf, SpotMarksPayload> STREAM_CODEC =
            StreamCodec.of(SpotMarksPayload::write, SpotMarksPayload::read);

    private static void write(FriendlyByteBuf buf, SpotMarksPayload payload) {
        buf.writeVarInt(payload.marks.size());

        for (Mark mark : payload.marks) {
            buf.writeVarInt(mark.entity);
            buf.writeDouble(mark.at.x);
            buf.writeDouble(mark.at.y);
            buf.writeDouble(mark.at.z);
            buf.writeVarInt(mark.ticks);
            buf.writeUtf(mark.name, 64);
        }

        buf.writeBoolean(payload.fresh);
    }

    private static SpotMarksPayload read(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<Mark> marks = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            int entity = buf.readVarInt();
            Vec3 at = new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
            int ticks = buf.readVarInt();
            String name = buf.readUtf(64);
            marks.add(new Mark(entity, at, ticks, name));
        }

        return new SpotMarksPayload(marks, buf.readBoolean());
    }

    @Override
    public CustomPacketPayload.Type<SpotMarksPayload> type() {
        return TYPE;
    }

    public static void handle(SpotMarksPayload payload, IPayloadContext context) {
        context.enqueueWork(() -> SpotMarks.receive(payload));
    }
}
