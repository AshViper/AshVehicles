package com.ashvehicles.client.sound;

import javax.annotation.Nullable;

import com.ashvehicles.entity.GroundVehicleEntity;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundEvent;

/**
 * 履帯を持つ車両が走る・その場で回る間の音。送信は無く、見えている動きから読む（{@link TurretSounds} と同じ）。
 * 録音は車両ファイルを問わず {@code ashvehicles:track.default}（{@code dev/tool/tracks/build.py}）。
 */
public final class TrackSounds {
    private static final int RETRY_TICKS = 5;

    public static final LiveSounds<GroundVehicleEntity> SOUNDS =
            new LiveSounds<>(GroundVehicleEntity.class, RETRY_TICKS, TrackSounds::start);

    @Nullable
    private static TrackSoundInstance start(GroundVehicleEntity vehicle) {
        if (vehicle.getStats().isShip()
                || vehicle.getStats().model().track().isEmpty()
                || TrackSoundInstance.effort(vehicle) <= 0.0F
                || EntitySoundInstance.falloff(vehicle, TrackSoundInstance.RANGE) <= 0.0F
                || !ModSounds.exists(Minecraft.getInstance().getSoundManager(), ModSounds.TRACK)) {
            return null;
        }

        return new TrackSoundInstance(vehicle, SoundEvent.createVariableRangeEvent(ModSounds.TRACK));
    }

    private TrackSounds() {
    }
}
