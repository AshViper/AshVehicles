package com.ashvehicles.client.renderer;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.vehicle.VehicleShape;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * 艦の白波。艦首のしぶきと開く波、舷側の泡、艦尾の航跡を {@link SmokeCloud} の白い玉で出す。
 *
 * <p>玉は出た場所に残るので、艦が走り抜けるだけで尾になる。見た目だけの物で、各クライアントが自分の見ている
 * 艦の動きから作る。送る物は何も無い。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class ShipWake {
    /** これより遅い艦は波を立てない（ブロック/tick）。 */
    private static final double MIN_SPEED = 0.08;

    private static final int FOAM = 0xF4F9FC;

    /** 舷側の泡を、片舷につき毎 tick いくつ撒くか。 */
    private static final int FLANK_PUFFS = 6;

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;

        if (level == null || minecraft.isPaused()) {
            return;
        }

        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof GroundVehicleEntity ship && ship.getStats().isShip()) {
                follow(level, ship);
            }
        }
    }

    private static void follow(ClientLevel level, GroundVehicleEntity ship) {
        // 描画と同じ姿勢から取る。getYRot() は車体の向きと食い違うことがあり、波が船体から外れた。
        Vec3 nose = Attitude.nose(ship.getAttitude());
        Vec3 forward = new Vec3(nose.x, 0.0, nose.z).normalize();
        // 位置の差から読む。他人が操る艦の速度はこちらに届かない。後進では立てない。
        double speed = (ship.getX() - ship.xo) * forward.x + (ship.getZ() - ship.zo) * forward.z;

        if (speed < MIN_SPEED) {
            return;
        }

        // 全長と全幅は当たり判定箱から。エンティティの箱は艦の長さを知らない。
        double bow = 0.0;
        double stern = 0.0;
        double beam = 1.0;

        for (VehicleShape.Box box : ship.getStats().hitbox().shape().boxes()) {
            bow = Math.max(bow, box.offset().z + box.size().z * 0.5);
            stern = Math.min(stern, box.offset().z - box.size().z * 0.5);
            beam = Math.max(beam, Math.abs(box.offset().x));
        }

        Vec3 back = ship.position().add(forward.scale(stern * 0.95));
        double surface = surface(level, back, ship.getY() + ship.getStats().buoyancy().draught());

        if (Double.isNaN(surface)) {
            return;
        }

        float strength = (float) Mth.clamp(speed / 0.6, 0.35, 1.0);
        RandomSource random = level.random;
        Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
        Vec3 hull = new Vec3(ship.getX(), surface, ship.getZ());
        Vec3 front = hull.add(forward.scale(bow * 0.9));

        for (int side = -1; side <= 1; side += 2) {
            Vec3 out = right.scale(side);

            // 艦首で跳ね上がる水。
            SmokeCloud.foam(front.add(out).add(0.0, 0.5, 0.0),
                    out.scale(0.15 * strength).add(0.0, (0.15 + random.nextDouble() * 0.15) * strength, 0.0),
                    0.6F + strength * 0.6F, 2.5F, 0.92F, 0.35F, 20 + random.nextInt(15), 0.8F, FOAM);

            // 艦首から V 字に開いて残る波。
            if (ship.tickCount % 2 == 0) {
                SmokeCloud.foam(front.add(out.scale(2.0)).add(0.0, 0.4, 0.0), out.scale(0.3 * strength),
                        1.2F, 2.5F, 0.98F, 0.0F, 110 + random.nextInt(40), 0.55F * strength, FOAM);
            }

            // 舷側を流れる泡。艦首寄りほど濃く出す。
            for (int i = 0; i < FLANK_PUFFS; i++) {
                double t = (random.nextDouble() * random.nextDouble() + random.nextDouble()) * 0.5;
                // 喫水線の半幅。艦首は尖り、4割ほど下がると全幅になる。
                double half = beam * 0.85 * Math.sin(Math.min(t / 0.4, 1.0) * Math.PI * 0.5);
                Vec3 at = hull.add(forward.scale(Mth.lerp(t, bow * 0.9, stern * 0.95)))
                        .add(out.scale(half + 0.5 + random.nextDouble()));

                SmokeCloud.foam(at.add(0.0, 0.4, 0.0), out.scale(0.06 + random.nextDouble() * 0.06),
                        1.3F + random.nextFloat() * 0.7F, 2.2F, 0.95F, 0.0F, 35 + random.nextInt(30),
                        (float) (0.75 - t * 0.35) * strength, FOAM);
            }
        }

        // 艦尾の航跡。長く残って広がる。
        for (int i = -1; i <= 1; i++) {
            Vec3 at = hull.add(forward.scale(stern * 0.95))
                    .add(right.scale(i * beam * 0.5 + random.nextGaussian()));

            SmokeCloud.foam(at.add(0.0, 0.5, 0.0), right.scale(i * 0.04), 1.8F + random.nextFloat(), 3.0F,
                    0.98F, 0.0F, 200 + random.nextInt(60), 0.6F * strength, FOAM);
        }
    }

    /** その列の水面の高さ。水が無ければ NaN。 */
    private static double surface(ClientLevel level, Vec3 at, double waterline) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        for (int dy = 1; dy >= -2; dy--) {
            pos.set(at.x, waterline + dy, at.z);
            FluidState fluid = level.getFluidState(pos);

            if (fluid.is(FluidTags.WATER)) {
                return pos.getY() + fluid.getHeight(level, pos);
            }
        }

        return Double.NaN;
    }

    private ShipWake() {
    }
}
