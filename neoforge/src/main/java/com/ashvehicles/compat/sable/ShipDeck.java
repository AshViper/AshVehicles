package com.ashvehicles.compat.sable;

import java.util.UUID;

import javax.annotation.Nullable;

import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.network.DeckPayload;
import com.ashvehicles.vehicle.Attitude;

import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import org.joml.Vector3dc;
import org.joml.Vector3f;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Sable（Create Aeronautics）の動く構造物の甲板に立っている機体を、構造物と一緒に運ぶ。
 *
 * <h2>なぜ自前で運ぶのか</h2>
 *
 * <p>Sable は甲板の上の物を {@code Entity.move} の中で運ぶ。衝突を解いた後に、足元の構造物が動いた分を足す。
 * この MOD の機体はそこを通らない。地上車両は {@code setPos} で自分を置き、航空機は {@code move} を通っても
 * 立っているかどうかを素の直方体で問われる（機体が立つのは箱であって素の直方体ではない）。どちらも甲板に
 * 立ちはするが運ばれず、構造物が動くと置いていかれた。
 *
 * <h2>3つの手</h2>
 *
 * <ol>
 * <li><b>運ぶ</b>（{@link #carry}、物理を回している側、tick の頭）。前 tick の終わりの位置を構造物の前の姿勢
 * （{@code lastPose}）で構造物の座標へ戻し、今の姿勢（{@code logicalPose}）で世界へ出し直す。Sable 自身が
 * {@code EntitySubLevelUtil.setOldPosNoMovement} でやっているのと同じ1歩で、構造物の物理の tick が機体の tick の
 * 前でも後でも同じ答えになる。向きは垂直軸回りの成分だけ足す。傾きは機体が自分の接地で決める。</li>
 * <li><b>書き留めて配る</b>（{@link #settle}、物理を回している側、tick の終わり）。甲板の上のどこに、どちらを
 * 向いて立っているかを構造物の座標で測る。サーバーなら同期データへ、運転しているクライアントなら
 * {@link DeckPayload} でサーバーへ。</li>
 * <li><b>置く</b>（{@link #settle}、それ以外の側、tick の終わり）。配られた甲板の上の位置を、<em>自分が見ている</em>
 * 構造物の姿勢で世界へ出す。</li>
 * </ol>
 *
 * <p>3つめが要るのは、構造物の姿勢が側ごとに違う瞬間のものだからだ。クライアントの構造物はサーバーより補間の
 * ぶん（既定 1.5 tick）遅れて見えている。機体の位置を世界座標で配ると、速く動く甲板の上では受け取った側で
 * 機体が甲板からずれ、サーバーでは運転者の見ていた甲板の位置から 1.5 tick 分ずれた所に箱が立つ。甲板からの
 * 相対で配れば、どの側でも甲板の同じ場所に立つ。
 *
 * <h2>離れる時</h2>
 *
 * <p>足元を一瞬見失っても（段差で跳ねた、脚が沈んだ）すぐには手放さない。{@link #GRACE} tick の間は、構造物の上に
 * いる限り運び続ける。本当に離れた時は、構造物がその点で1 tick に動いていた分を機体の速度として持ち越す
 * （{@link VehicleEntityBase#leaveDeck}）。動いている甲板から飛び立った機体が、離れた瞬間に後ろへ置いていかれない。
 *
 * <p><b>このクラスは Sable が読み込まれている時にしか触ってはならない。</b> 参照している companion の型は
 * Sable の jar の中にしか無い。呼び出しは {@link VehicleEntityBase} が {@code ModList} で門番している。
 */
public final class ShipDeck {
    /** 足元を探す深さ。原点は車輪の最下点なので、沈み込みとサスペンションの分だけ下まで見る。 */
    private static final double[] DEPTHS = {0.2, 0.7, 1.2};

    /** 足元を探す点の、機体の箱全体の水平の半幅に対する割合。主翼の先は甲板の外にあってよい。 */
    private static final double SPREAD = 0.25;

    /** 足元を見失ってから手放すまでの猶予（tick）。 */
    private static final int GRACE = 6;

    /** 猶予の間に、構造物の箱からどれだけ上まで離れても運び続けるか（ブロック）。 */
    private static final double GRACE_ABOVE = 3.0;

    /** 構造物を探す範囲（ブロック）。機体の周りのこの広さに、立っている構造物の箱が掛かっていなければならない。 */
    private static final double FIND_REACH = 8.0;

    /** 運転クライアントが位置を送り直す閾値。これより動いていなければ送らない。 */
    private static final double SEND_MOVE = 1.0E-3;
    private static final float SEND_TURN = 0.05F;

    /** 変わらなくても送り直す間隔（tick）。取りこぼしを拾う。 */
    private static final int SEND_REFRESH = 20;

    private ShipDeck() {
    }

    /** 機体ごとの覚え書き。{@link VehicleEntityBase#deckMemory} に預ける。 */
    private static final class Memory {
        /** 物理を回している側で、今立っている（とみなしている）構造物。 */
        @Nullable
        UUID deck;
        int grace;
        /** 最後に運んだ tick に、構造物が機体の点で動いた分。離れる時に持ち越す。 */
        Vec3 shift = Vec3.ZERO;
        /** 前 tick にこの側が物理を回していたか。操縦の交代で覚えを持ち越さないため。 */
        boolean simulated;

        /** 運転クライアントが最後に送った物。 */
        @Nullable
        UUID sentDeck;
        Vector3f sentAt = new Vector3f();
        float sentYaw;
        int sentAge = Integer.MAX_VALUE;
        boolean sentAny;
    }

    private static Memory memory(VehicleEntityBase machine) {
        if (machine.deckMemory() instanceof Memory memory) {
            return memory;
        }

        Memory memory = new Memory();
        machine.setDeckMemory(memory);

        return memory;
    }

    // ------------------------------------------------------------------
    // 運ぶ
    // ------------------------------------------------------------------

    /**
     * 機体が甲板に立っていれば、構造物がこの tick に進んだ分と回った分だけ運ぶ。物理を回している側だけが呼ぶ。
     */
    public static void carry(VehicleEntityBase machine) {
        Level level = machine.level();
        Memory memory = memory(machine);
        Vec3 at = machine.position();

        // この側が物理を受け取ったばかり（乗り込んだ・降りた）。前に回していた時の甲板と速度は、その後
        // 別の側が動かしていたので当てにならない。足元から測り直す。
        if (!memory.simulated) {
            memory.deck = null;
            memory.shift = Vec3.ZERO;
        }

        SubLevelAccess deck = deckUnder(level, machine, at);

        if (deck != null) {
            memory.deck = deck.getUniqueId();
            memory.grace = GRACE;
        } else if (memory.deck != null && memory.grace > 0) {
            deck = find(level, at, memory.deck);

            if (deck != null && above(deck, at)) {
                memory.grace--;
            } else {
                deck = null;
            }
        }

        if (deck == null) {
            if (memory.deck != null) {
                memory.deck = null;
                machine.leaveDeck(memory.shift);
                memory.shift = Vec3.ZERO;
            }

            return;
        }

        Pose3dc last = deck.lastPose();
        Pose3dc now = deck.logicalPose();
        Vec3 moved = now.transformPosition(last.transformPositionInverse(at));

        memory.shift = moved.subtract(at);

        if (memory.shift.lengthSqr() > 0.0) {
            machine.setPos(moved);
        }

        float heading = Attitude.heading(machine.getAttitude());
        Vec3 turned = now.transformNormal(last.transformNormalInverse(nose(heading)));
        Float after = headingOf(turned);

        if (after != null) {
            float turn = Mth.wrapDegrees(after - heading);

            if (Math.abs(turn) > 1.0E-5F) {
                machine.turnWithDeck(turn);
            }
        }
    }

    // ------------------------------------------------------------------
    // 書き留めて配る／置く
    // ------------------------------------------------------------------

    /**
     * tick の終わり、箱を置く直前。物理を回している側は甲板の上の位置を配り、他の側はその位置へ置く。
     */
    public static void settle(VehicleEntityBase machine) {
        boolean simulating = machine.isControlledByLocalInstance();

        memory(machine).simulated = simulating;

        if (machine.isPassenger()) {
            // 乗っている物が運ぶ。甲板の覚えは捨てる——降ろされた時に、乗る前の甲板へ引き戻されないように。
            memory(machine).deck = null;

            if (simulating) {
                publish(machine, null, null, 0.0F);
            }

            return;
        }

        if (simulating) {
            note(machine);
        } else {
            follow(machine);
        }
    }

    /** 物理を回している側。甲板の上の位置を測って配る。 */
    private static void note(VehicleEntityBase machine) {
        Memory memory = memory(machine);
        SubLevelAccess deck = memory.deck == null ? null : find(machine.level(), machine.position(), memory.deck);

        if (deck == null) {
            publish(machine, null, null, 0.0F);

            return;
        }

        Pose3dc now = deck.logicalPose();
        Vector3dc pivot = now.rotationPoint();
        Vec3 local = now.transformPositionInverse(machine.position());
        Vector3f at = new Vector3f((float) (local.x - pivot.x()), (float) (local.y - pivot.y()),
                (float) (local.z - pivot.z()));
        Float yaw = headingOf(now.transformNormalInverse(nose(Attitude.heading(machine.getAttitude()))));

        publish(machine, deck.getUniqueId(), at, yaw == null ? 0.0F : yaw);
    }

    /** それ以外の側。配られた甲板の上の位置へ、自分が見ている構造物の姿勢で置く。 */
    private static void follow(VehicleEntityBase machine) {
        UUID id = machine.deck();

        if (id == null) {
            return;
        }

        SubLevelAccess deck = find(machine.level(), machine.position(), id);

        // この側にその構造物が無い（追跡範囲の外、まだ届いていない）。世界座標の同期に任せる。
        if (deck == null) {
            return;
        }

        Pose3dc now = deck.logicalPose();
        Vector3dc pivot = now.rotationPoint();
        Vector3f at = machine.deckAt();
        Vec3 want = now.transformPosition(new Vec3(pivot.x() + at.x(), pivot.y() + at.y(), pivot.z() + at.z()));

        machine.setPos(want);

        Float heading = headingOf(now.transformNormal(nose(machine.deckYaw())));

        if (heading != null) {
            float turn = Mth.wrapDegrees(heading - Attitude.heading(machine.getAttitude()));

            if (Math.abs(turn) > 1.0E-5F) {
                machine.turnWithDeck(turn);
            }
        }
    }

    /**
     * 甲板の上の位置を配る。サーバーは同期データへ書く（変わった時だけ送られる）。運転クライアントは変わった
     * 時と、変わらなくても {@link #SEND_REFRESH} tick ごとにサーバーへ送る。
     */
    private static void publish(VehicleEntityBase machine, @Nullable UUID deck, @Nullable Vector3f at, float yaw) {
        Vector3f where = at == null ? new Vector3f() : at;

        if (!machine.level().isClientSide) {
            if (deck != null || machine.deck() != null) {
                machine.setDeck(deck, where, yaw);
            }

            return;
        }

        Memory memory = memory(machine);
        boolean changed = !memory.sentAny
                || !java.util.Objects.equals(deck, memory.sentDeck)
                || (deck != null && (where.distanceSquared(memory.sentAt) > SEND_MOVE * SEND_MOVE
                        || Math.abs(Mth.wrapDegrees(yaw - memory.sentYaw)) > SEND_TURN));

        memory.sentAge++;

        // 甲板に立っていないことは、変わった時に1度言えば足りる。
        if (!changed && (deck == null || memory.sentAge < SEND_REFRESH)) {
            return;
        }

        PacketDistributor.sendToServer(new DeckPayload(machine.getId(), java.util.Optional.ofNullable(deck),
                where, yaw));
        memory.sentDeck = deck;
        memory.sentAt = new Vector3f(where);
        memory.sentYaw = yaw;
        memory.sentAge = 0;
        memory.sentAny = true;
    }

    // ------------------------------------------------------------------
    // 甲板を探す
    // ------------------------------------------------------------------

    /**
     * 機体の足元にある構造物。無ければ null。
     *
     * <p>機体の位置は前 tick の終わりの物なので、構造物の前の姿勢で構造物の座標へ戻してから、そこにある
     * ブロックを読む。構造物のブロックは同じワールドの遠くの区画（plot）に本物のブロックとして置かれている。
     */
    @Nullable
    private static SubLevelAccess deckUnder(Level level, VehicleEntityBase machine, Vec3 at) {
        AABB bounds = machine.placedBounds();
        double halfX = bounds == null ? 0.5 : (bounds.maxX - bounds.minX) * 0.5;
        double halfZ = bounds == null ? 0.5 : (bounds.maxZ - bounds.minZ) * 0.5;
        double reach = DEPTHS[DEPTHS.length - 1];
        BoundingBox3d below = new BoundingBox3d(at.x - halfX, at.y - reach - 0.5, at.z - halfZ,
                at.x + halfX, at.y + 0.5, at.z + halfZ);

        double dx = halfX * SPREAD;
        double dz = halfZ * SPREAD;
        double[][] offsets = {{0.0, 0.0}, {dx, 0.0}, {-dx, 0.0}, {0.0, dz}, {0.0, -dz}};

        for (SubLevelAccess deck : SableCompanion.INSTANCE.getAllIntersecting(level, below)) {
            Pose3dc last = deck.lastPose();

            for (double[] offset : offsets) {
                for (double depth : DEPTHS) {
                    Vec3 local = last.transformPositionInverse(
                            new Vec3(at.x + offset[0], at.y - depth, at.z + offset[1]));
                    BlockPos pos = BlockPos.containing(local);

                    if (!level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()) {
                        return deck;
                    }
                }
            }
        }

        return null;
    }

    /** 機体の近くにある、その id の構造物。無ければ null。 */
    @Nullable
    private static SubLevelAccess find(Level level, Vec3 at, UUID id) {
        BoundingBox3d around = new BoundingBox3d(at.x - FIND_REACH, at.y - FIND_REACH, at.z - FIND_REACH,
                at.x + FIND_REACH, at.y + FIND_REACH, at.z + FIND_REACH);

        for (SubLevelAccess deck : SableCompanion.INSTANCE.getAllIntersecting(level, around)) {
            if (id.equals(deck.getUniqueId())) {
                return deck;
            }
        }

        return null;
    }

    /** 猶予の間、まだ構造物の上にいるか。水平には構造物の箱の内側、高さは箱の上から少しまで。 */
    private static boolean above(SubLevelAccess deck, Vec3 at) {
        AABB box = deck.boundingBox().toMojang();

        return at.x >= box.minX - 1.0 && at.x <= box.maxX + 1.0
                && at.z >= box.minZ - 1.0 && at.z <= box.maxZ + 1.0
                && at.y >= box.minY - 1.0 && at.y <= box.maxY + GRACE_ABOVE;
    }

    // ------------------------------------------------------------------
    // 方位
    // ------------------------------------------------------------------

    /** その方位を向いた水平の単位ベクトル。Minecraft の流儀（増えると +Z から −X へ）。 */
    private static Vec3 nose(float heading) {
        double radians = Math.toRadians(heading);

        return new Vec3(-Math.sin(radians), 0.0, Math.cos(radians));
    }

    /** ベクトルの水平成分の方位。ほぼ真上・真下を向いていて決まらなければ null。 */
    @Nullable
    private static Float headingOf(Vec3 direction) {
        if (direction.x * direction.x + direction.z * direction.z < 1.0E-8) {
            return null;
        }

        return (float) (Mth.atan2(-direction.x, direction.z) * (180.0 / Math.PI));
    }
}
