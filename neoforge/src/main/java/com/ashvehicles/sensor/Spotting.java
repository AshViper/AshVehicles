package com.ashvehicles.sensor;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.ai.core.AiDirector;
import com.ashvehicles.ai.perception.LineOfSight;
import com.ashvehicles.ai.perception.ThreatModel;
import com.ashvehicles.ai.perception.WeaponReach;
import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.match.Deathmatch;
import com.ashvehicles.match.MatchState;
import com.ashvehicles.match.MatchTeam;
import com.ashvehicles.network.SpotMarksPayload;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * スポット。照準の先に見付けた敵を、味方全員の画面に印として出す。サーバーのみ。
 *
 * <p><b>誰と共有するか。</b> 試合中で陣営に入っていればその陣営の全員（{@code m:}）、バニラのスコアボードチームに
 * 入っていればそのチーム（{@code v:}）、どちらでもなければ自分だけ（{@code p:}）。試合の陣営なら、同じ陣営の AI の
 * 敵情（{@code TeamIntel}）にも入る——人の目が AI の目にもなる。
 *
 * <p><b>確かめること。</b> 相手は壊れていない機体で、味方ではなく、{@link #RANGE} の内にいて、ブロックに遮られて
 * いない。射線はロードされていない chunk の上では「分からない」と答える（{@link LineOfSight#trace}）ので、それは
 * 通す——遠くの空の敵は大抵そこにいる。照準の向きはクライアントのカメラ（三人称・砲手照準・マウス操縦）で、
 * サーバーは知らないので見ない。
 *
 * <p>印は {@link #DURATION} で消え、もう一度スポットすれば延びる。陣営へは変わったときと {@link #BROADCAST} ごとに
 * 位置付きで配る（{@link SpotMarksPayload}）。
 */
@EventBusSubscriber(modid = AshVehicles.MODID)
public final class Spotting {
    /** スポットできる距離（ブロック）。 */
    public static final double RANGE = 3000.0;

    /** 印が残る長さ（tick）。 */
    public static final int DURATION = 200;

    /** 同じ者が続けてスポットできる間隔（tick）。 */
    private static final int COOLDOWN = 10;

    /** 陣営へ位置を配り直す間隔（tick）。 */
    private static final int BROADCAST = 10;

    /** 1件のスポット。 */
    private static final class Mark {
        final Entity target;
        long until;

        Mark(Entity target, long until) {
            this.target = target;
            this.until = until;
        }
    }

    /** 共有先の鍵 → (エンティティ ID → 印)。 */
    private static final Map<String, Map<Integer, Mark>> MARKS = new HashMap<>();

    /** 最後にスポットした時刻。 */
    private static final Map<UUID, Long> LAST = new HashMap<>();

    private Spotting() {
    }

    /** プレイヤーがスポットのキーを押した。 */
    public static void spot(ServerPlayer player, int targetId) {
        MinecraftServer server = player.getServer();

        if (server == null || player.isSpectator() || !player.isAlive()) {
            return;
        }

        long now = server.overworld().getGameTime();
        Long last = LAST.get(player.getUUID());

        if (last != null && now - last < COOLDOWN) {
            return;
        }

        LAST.put(player.getUUID(), now);

        Entity raw = player.level().getEntity(targetId);
        Entity target = raw instanceof VehiclePart part && part.getParent() != null ? part.getParent() : raw;

        if (!(target instanceof VehicleEntityBase machine) || machine.isWrecked() || machine.isRemoved()
                || player.getVehicle() == machine) {
            return;
        }

        Entity eyeOf = player.getVehicle() != null ? player.getVehicle() : player;
        Vec3 eye = player.getEyePosition();
        Vec3 sight = LineOfSight.sightOf(machine);

        if (eye.distanceToSqr(sight) > RANGE * RANGE) {
            player.displayClientMessage(Component.translatable("message.ashvehicles.spot_too_far"), true);

            return;
        }

        String key = groupOf(server, player);
        MatchState state = MatchState.of(server);

        if (friendly(state, key, player, machine)) {
            return;
        }

        if (LineOfSight.trace(player.level(), eye, sight, eyeOf) == LineOfSight.Result.BLOCKED) {
            player.displayClientMessage(Component.translatable("message.ashvehicles.spot_blocked"), true);

            return;
        }

        Map<Integer, Mark> marks = MARKS.computeIfAbsent(key, ignored -> new HashMap<>());
        Mark mark = marks.get(machine.getId());
        boolean fresh = mark == null;

        if (fresh) {
            marks.put(machine.getId(), new Mark(machine, now + DURATION));
        } else {
            mark.until = now + DURATION;
        }

        tellIntel(state, key, player, machine, now);
        player.level().playSound(null, player.getX(), player.getY(), player.getZ(), SoundEvents.NOTE_BLOCK_BELL.value(),
                SoundSource.PLAYERS, 0.35F, 1.6F);
        send(server, key, marks, now, fresh);
    }

    /** 共有先の鍵。 */
    private static String groupOf(MinecraftServer server, ServerPlayer player) {
        MatchState state = MatchState.of(server);

        if (state.isRunning()) {
            MatchTeam team = state.teamOf(player.getUUID());

            if (team != null) {
                return "m:" + team.id();
            }
        }

        PlayerTeam team = player.getTeam();

        return team != null ? "v:" + team.getName() : "p:" + player.getUUID();
    }

    /** 相手が自分の側か。試合の陣営か、バニラのチームで見る。 */
    private static boolean friendly(MatchState state, String key, ServerPlayer player, VehicleEntityBase machine) {
        if (key.startsWith("m:")) {
            String theirs = Deathmatch.teamIdOf(state, machine);

            return theirs != null && theirs.equals(key.substring(2));
        }

        return Iff.friendly(player, machine);
    }

    /** 試合の陣営なら、同じ陣営の AI にも見えたことにする。 */
    private static void tellIntel(MatchState state, String key, ServerPlayer player, VehicleEntityBase machine,
            long now) {
        if (!key.startsWith("m:")) {
            return;
        }

        WeaponReach theirs = WeaponReach.of(machine);
        boolean flying = machine instanceof AircraftEntity && !machine.onGround();
        double capability = player.getVehicle() instanceof VehicleEntityBase mine
                ? ThreatModel.capability(machine, theirs, mine) : 0.5;

        AiDirector.brain(key.substring(2)).intel().report(machine, LineOfSight.sightOf(machine), machine.getVelocity(),
                capability, theirs.rangeAgainst(false), flying, now);
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();

        if (MARKS.isEmpty() || server.getTickCount() % BROADCAST != 0) {
            return;
        }

        long now = server.overworld().getGameTime();
        Iterator<Map.Entry<String, Map<Integer, Mark>>> groups = MARKS.entrySet().iterator();

        while (groups.hasNext()) {
            Map.Entry<String, Map<Integer, Mark>> group = groups.next();
            Map<Integer, Mark> marks = group.getValue();
            int before = marks.size();

            marks.values().removeIf(mark -> mark.until <= now || gone(mark.target));

            if (marks.isEmpty()) {
                // 最後の1件が消えたことは伝える。伝えなければ受け手の印は時間切れまで残るだけだが、壊れた機体の印は
                // すぐ消したい。
                if (before > 0) {
                    send(server, group.getKey(), marks, now, false);
                }

                groups.remove();
                continue;
            }

            send(server, group.getKey(), marks, now, false);
        }
    }

    private static boolean gone(Entity target) {
        return target.isRemoved() || target instanceof VehicleEntityBase machine && machine.isWrecked();
    }

    private static void send(MinecraftServer server, String key, Map<Integer, Mark> marks, long now, boolean fresh) {
        List<SpotMarksPayload.Mark> list = new ArrayList<>(marks.size());

        for (Map.Entry<Integer, Mark> entry : marks.entrySet()) {
            Mark mark = entry.getValue();
            String name = mark.target instanceof VehicleEntityBase machine ? machine.getVehicleId().toString() : "";

            list.add(new SpotMarksPayload.Mark(entry.getKey(), mark.target.position(), (int) (mark.until - now),
                    name));
        }

        SpotMarksPayload payload = new SpotMarksPayload(list, fresh);

        for (ServerPlayer member : members(server, key)) {
            PacketDistributor.sendToPlayer(member, payload);
        }
    }

    /** 鍵の共有先にいる、今つながっている者。 */
    private static List<ServerPlayer> members(MinecraftServer server, String key) {
        List<ServerPlayer> members = new ArrayList<>();
        String id = key.substring(2);

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (key.startsWith("m:")) {
                MatchTeam team = MatchState.of(server).teamOf(player.getUUID());

                if (team != null && team.id().equals(id)) {
                    members.add(player);
                }
            } else if (key.startsWith("v:")) {
                PlayerTeam team = player.getTeam();

                if (team != null && team.getName().equals(id)) {
                    members.add(player);
                }
            } else if (player.getUUID().toString().equals(id)) {
                members.add(player);
            }
        }

        return members;
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        MARKS.clear();
        LAST.clear();
    }
}
