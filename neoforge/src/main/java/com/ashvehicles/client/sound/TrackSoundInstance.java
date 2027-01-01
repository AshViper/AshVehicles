package com.ashvehicles.client.sound;

import com.ashvehicles.entity.GroundVehicleEntity;

import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;

/** 1両の履帯。音量と音程は速さで決まり、止まれば消える。 */
public class TrackSoundInstance extends EntitySoundInstance<GroundVehicleEntity> {
    static final double RANGE = 64.0;

    /** この速さ（ブロック/tick、約 36 km/h）で全音量。 */
    private static final float FULL_SPEED = 0.5F;
    /** 旋回の度/tick をブロック/tick に直す係数。履帯中心が旋回軸から約 1.5 ブロック。 */
    private static final float TURN_ARM = 1.5F * Mth.DEG_TO_RAD;
    /** これより遅ければ停車。同期の揺れで唸らないため。 */
    private static final float MOVING = 0.01F;

    private static final float VOLUME = 0.8F;
    private static final float RATE = 0.3F;

    private float effort;

    public TrackSoundInstance(GroundVehicleEntity vehicle, SoundEvent sound) {
        super(vehicle, sound, SoundSource.NEUTRAL, 10);
    }

    /** 0（停車）〜1（全速）。速度は操縦していない側ではゼロになるので、位置の差で読む。 */
    static float effort(GroundVehicleEntity vehicle) {
        float speed = (float) Math.hypot(vehicle.getX() - vehicle.xo, vehicle.getZ() - vehicle.zo)
                + Math.abs(Mth.wrapDegrees(vehicle.getYRot() - vehicle.yRotO)) * TURN_ARM;

        return speed < MOVING || vehicle.isPassenger() ? 0.0F : Math.min(1.0F, speed / FULL_SPEED);
    }

    @Override
    protected void update() {
        float demand = effort(this.entity());

        this.effort = approach(this.effort, demand, RATE);

        float falloff = this.falloff(RANGE);

        // 歩く速さでも聞こえるよう、音量は速さの平方根。
        this.volume = VOLUME * Mth.sqrt(this.effort) * falloff;
        this.note = Mth.lerp(this.effort, 0.8F, 1.2F);

        this.heard(demand > 0.0F ? falloff > 0.0F : this.effort > SILENCE);
    }
}
