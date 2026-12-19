package com.ashvehicles.client;

import java.util.ArrayList;
import java.util.List;

import javax.annotation.Nullable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.RocketEntity;
import com.ashvehicles.weapon.WeaponDefinition;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

/**
 * 爆弾・ミサイル・ロケットを撃ったあと引き金を押し続けると、カメラがその弾の後ろへ付いていく。離せば戻る。
 *
 * <p><b>どの弾を追うか。</b>自分が乗っている車両（ルート）から出た {@link RocketEntity} のうち、兵装の種類が
 * rocket・missile・bomb のもの。砲弾も RocketEntity で飛ぶことがあるが、種類が gun なので拾わない。
 * rocket/missile/bomb は1押し1発（{@link WeaponDefinition.Type#isSingleShot}）なので、押し続けている間に
 * 次の弾が出て追う先が入れ替わることは無い。
 *
 * <p><b>拾い方。</b>弾はサーバーでしか生まれず、クライアントには1往復後に現れる。ワールドに入った瞬間は
 * まだ生成データ（撃った車両の id）を読んでいないので、入った物を控えておき、次の tick で持ち主を見る。
 * そのとき引き金がまだ押されていれば候補にし、さらに {@link #HOLD_TICKS} 押し続けたらカメラを移す。短い
 * クリックでは画面が飛ばない。
 *
 * <p><b>カメラ。</b>角度は {@link ViewportEvent.ComputeCameraAngles} で、位置は
 * {@link com.ashvehicles.mixin.CameraMixin} の末尾で置く（位置はイベントの後でバニラに上書きされるため。
 * {@link ChaseCamera} と同じ事情）。向きは弾の速度へ tick ごとに寄せた方向で、弾の少し後ろ・上から見る。
 * プレイヤー自身の視線は触らないので、マウス操縦の機体はその間も同じ照準を保つ。画面の HUD は機体の
 * 目の位置から投影しているので、追っている間は描かない。
 *
 * <p>弾が消えたら（着弾・炸裂・追跡範囲外）最後の位置に {@link #LINGER_TICKS} だけ留まって爆発を見せ、
 * それから戻る。引き金を離せばいつでもすぐ戻る。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class WeaponCam {
    /** 弾が現れてからカメラを移すまでに押し続ける tick 数。 */
    private static final int HOLD_TICKS = 6;
    /** 弾が消えてから戻るまで、その場に留まる tick 数。 */
    private static final int LINGER_TICKS = 30;
    /** 弾の後ろへ下がる距離と、上へ上がる高さ（ブロック）。 */
    private static final double BACK = 7.0;
    private static final double UP = 1.6;
    /** 1 tick で速度方向へ寄せる割合。急旋回するミサイルでも画面が跳ねない程度に。 */
    private static final double TURN = 0.3;

    /** ワールドに入ったばかりで、まだ持ち主を見ていない弾。 */
    private static final List<RocketEntity> joined = new ArrayList<>();

    @Nullable
    private static RocketEntity followed;
    /** 候補を拾ってから押し続けた tick 数。 */
    private static int held;
    /** 弾が消えてから経った tick 数。−1 なら弾はまだ生きている。 */
    private static int gone = -1;

    private static Vec3 where = Vec3.ZERO;
    private static Vec3 wherePrev = Vec3.ZERO;
    private static Vec3 dir = new Vec3(0.0, 0.0, 1.0);
    private static Vec3 dirPrev = dir;

    private WeaponCam() {
    }

    /** カメラが弾を追っているか。 */
    public static boolean isFollowing() {
        return followed != null && held >= HOLD_TICKS;
    }

    @SubscribeEvent
    public static void onEntityJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() && event.getEntity() instanceof RocketEntity rocket) {
            joined.add(rocket);
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        boolean trigger = player != null && player.isPassenger() && minecraft.screen == null
                && minecraft.options.keyAttack.isDown();

        List<RocketEntity> arrived = new ArrayList<>(joined);
        joined.clear();

        if (!trigger) {
            stop();
            return;
        }

        if (followed == null) {
            Entity vehicle = player.getRootVehicle();

            for (RocketEntity rocket : arrived) {
                if (!rocket.isRemoved() && rocket.firedFromId() == vehicle.getId() && follows(rocket)) {
                    begin(rocket);
                    break;
                }
            }

            return;
        }

        held++;
        dirPrev = dir;
        wherePrev = where;

        if (gone < 0 && followed.isRemoved()) {
            gone = 0;
        }

        if (gone >= 0) {
            // 消えた位置で止まって爆発を見る。向きはそのまま。
            if (++gone > LINGER_TICKS) {
                stop();
            }

            return;
        }

        where = followed.position();
        Vec3 velocity = followed.getDeltaMovement();

        if (velocity.lengthSqr() > 1.0E-4) {
            Vec3 turned = dir.add(velocity.normalize().subtract(dir).scale(TURN));
            dir = turned.lengthSqr() < 1.0E-6 ? dir : turned.normalize();
        }
    }

    /** 追う種類の弾か。撃つ兵装のうち、1押しで1発出て自分で飛んでいく物。 */
    private static boolean follows(RocketEntity rocket) {
        WeaponDefinition.Type type = rocket.getWeapon().type();

        return type == WeaponDefinition.Type.ROCKET || type == WeaponDefinition.Type.MISSILE
                || type == WeaponDefinition.Type.BOMB;
    }

    private static void begin(RocketEntity rocket) {
        followed = rocket;
        held = 0;
        gone = -1;
        where = rocket.position();
        wherePrev = where;

        Vec3 velocity = rocket.getDeltaMovement();
        dir = velocity.lengthSqr() > 1.0E-4 ? velocity.normalize() : Vec3.directionFromRotation(0.0F, rocket.getYRot());
        dirPrev = dir;
    }

    private static void stop() {
        followed = null;
        held = 0;
        gone = -1;
    }

    private static Vec3 sight(float partialTick) {
        Vec3 blended = dirPrev.lerp(dir, partialTick);

        return blended.lengthSqr() < 1.0E-6 ? dir : blended.normalize();
    }

    /**
     * 角度。機体・車両のハンドラ（NORMAL）が代入した後、揺れ（LOWEST、足し算）の前に置き換える。爆風の揺れは
     * 弾のカメラにも乗る。
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        if (!isFollowing()) {
            return;
        }

        Vec3 look = sight((float) event.getPartialTick());

        event.setYaw((float) (Mth.atan2(-look.x, look.z) * Mth.RAD_TO_DEG));
        event.setPitch((float) (Math.asin(Mth.clamp(-look.y, -1.0, 1.0)) * Mth.RAD_TO_DEG));
        event.setRoll(0.0F);
    }

    /**
     * 位置。{@link com.ashvehicles.mixin.CameraMixin} から、車両のハンドラの後に呼ばれる。追っていれば
     * true を返し、ミキシンはカメラを三人称扱いにする（乗員の体が描かれ、手は描かれない）。
     */
    public static boolean placeCamera(Camera camera, float partialTick) {
        if (!isFollowing()) {
            return false;
        }

        RocketEntity rocket = followed;
        Vec3 at = gone < 0 && rocket != null ? rocket.getPosition(partialTick) : wherePrev.lerp(where, partialTick);

        camera.setPosition(at.subtract(sight(partialTick).scale(BACK)).add(0.0, UP, 0.0));

        return true;
    }

    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        if (isFollowing()) {
            event.setCanceled(true);
        }
    }

    /** 機体と車両の HUD は乗員の目から投影しているので、カメラが外にある間は描かない。 */
    @SubscribeEvent
    public static void onRenderGuiLayer(RenderGuiLayerEvent.Pre event) {
        if (!isFollowing() || !AshVehicles.MODID.equals(event.getName().getNamespace())) {
            return;
        }

        String path = event.getName().getPath();

        if (path.equals("aircraft_hud") || path.equals("vehicle_hud")) {
            event.setCanceled(true);
        }
    }
}
