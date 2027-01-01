package com.ashvehicles.client.renderer;

import java.util.HashMap;
import java.util.Map;

import com.ashvehicles.aircraft.AircraftDefinition;
import com.ashvehicles.client.model.BakedGeometry;
import com.ashvehicles.client.model.WheelGround;
import com.ashvehicles.vehicle.Ride;
import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.vehicle.CarrierLayout;
import com.ashvehicles.vehicle.GroundVehicleDefinition;
import com.ashvehicles.vehicle.VehicleChassis;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.minecraft.util.Mth;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * One frame's pose of a {@link BbModelRenderer.Model}: the bone rules of 1.21.1's AircraftModel, GroundVehicleModel
 * and VehicleGeoModel. GeckoLib's baked bones are in Blockbench's own space, so the figures and signs carry over.
 *
 * <p>shortcut: gear animations sampled straight between keyframes; that returns with the GeckoLib 5 models.
 */
public final class BonePoser {
    public interface Posing<T> {
        void pose(BonePoser poser, T machine, float partialTick);
    }

    /** Degrees added to the rest rotation, and GeckoLib's offset (its x points against Blockbench's). */
    private static final class Change {
        final Vector3f turn = new Vector3f();
        final Vector3f move = new Vector3f();
    }

    private final BbModelRenderer.Model model;
    private final Map<BbModelRenderer.Bone, Change> changes = new HashMap<>();

    BonePoser(BbModelRenderer.Model model) {
        this.model = model;
    }

    Matrix4f[] matrices() {
        Matrix4f[] matrices = new Matrix4f[this.model.bones().size()];
        Map<BbModelRenderer.Bone, Matrix4f> done = new HashMap<>();

        for (int index = 0; index < matrices.length; index++) {
            BbModelRenderer.Bone bone = this.model.bones().get(index);
            Matrix4f matrix = bone.parent == null
                    ? new Matrix4f().scaling(1.0F / 16.0F) : new Matrix4f(done.get(bone.parent));
            Change change = this.changes.get(bone);
            Vector3f turn = new Vector3f(bone.rest);

            if (change != null) {
                turn.add(change.turn);
                matrix.translate(-change.move.x, change.move.y, change.move.z);
            }

            matrix.translate(bone.pivot)
                    .rotateZ(turn.z * Mth.DEG_TO_RAD)
                    .rotateY(turn.y * Mth.DEG_TO_RAD)
                    .rotateX(turn.x * Mth.DEG_TO_RAD)
                    .translate(-bone.pivot.x, -bone.pivot.y, -bone.pivot.z);
            done.put(bone, matrix);
            matrices[index] = matrix;
        }

        return matrices;
    }

    public static void aircraft(BonePoser poser, AircraftEntity aircraft, float partialTick) {
        VehicleChassis.Model setup = aircraft.getStats().model();
        float elevator = deflection(-aircraft.getPitchDelta(), aircraft.getPitchRate(), 20.0F);
        float aileron = deflection(aircraft.getRollDelta(), aircraft.getRollRate(), 20.0F);
        float rudder = deflection(aircraft.getYawDelta(), aircraft.getYawRate(), 18.0F);
        float gear = aircraft.getGearProgress(partialTick);

        poser.x(setup.bone(AircraftDefinition.Bone.ELEVATOR_LEFT), elevator);
        poser.x(setup.bone(AircraftDefinition.Bone.ELEVATOR_RIGHT), elevator);
        poser.x(setup.bone(AircraftDefinition.Bone.AILERON_LEFT), aileron);
        poser.x(setup.bone(AircraftDefinition.Bone.AILERON_RIGHT), -aileron);
        poser.y(setup.bone(AircraftDefinition.Bone.RUDDER), rudder);
        poser.y(setup.bone(AircraftDefinition.Bone.RUDDER_LEFT), rudder);
        poser.y(setup.bone(AircraftDefinition.Bone.RUDDER_RIGHT), rudder);
        poser.x(setup.bone(AircraftDefinition.Bone.STICK), -elevator / 20.0F * 15.0F);
        poser.z(setup.bone(AircraftDefinition.Bone.STICK), -aileron / 20.0F * 15.0F);
        poser.x(setup.bone(AircraftDefinition.Bone.THROTTLE), -aircraft.getThrottle() * 40.0F);

        JsonObject raising = poser.model.animations().get("gear_up");

        if (raising != null && poser.model.animations().containsKey("gear_down")) {
            poser.play(raising, (1.0F - gear) * raising.get("length").getAsFloat());
        } else {
            float retracted = 1.0F - gear;

            poser.x(setup.bone(AircraftDefinition.Bone.NOSE_GEAR), retracted * 90.0F);
            poser.x(setup.bone(AircraftDefinition.Bone.LEFT_GEAR), retracted * 90.0F);
            poser.x(setup.bone(AircraftDefinition.Bone.RIGHT_GEAR), retracted * 90.0F);
            poser.z(setup.bone(AircraftDefinition.Bone.NOSE_GEAR_DOOR), gear * 85.0F);
            poser.z(setup.bone(AircraftDefinition.Bone.LEFT_GEAR_DOOR), gear * 85.0F);
            poser.z(setup.bone(AircraftDefinition.Bone.RIGHT_GEAR_DOOR), -gear * 85.0F);
        }

        float steer = aircraft.getWheelSteer(partialTick)
                * (aircraft.getStats().landingGear().steersFromBehind() ? -1.0F : 1.0F);
        String steered = setup.bone(AircraftDefinition.Bone.NOSE_STEER);
        poser.y(steered.isEmpty() ? setup.bone(AircraftDefinition.Bone.NOSE_GEAR) : steered, -steer * gear);

        float spin = aircraft.getWheelSpin(partialTick);
        poser.x(setup.bone(AircraftDefinition.Bone.NOSE_WHEEL), spin);
        poser.x(setup.bone(AircraftDefinition.Bone.LEFT_WHEEL), spin);
        poser.x(setup.bone(AircraftDefinition.Bone.RIGHT_WHEEL), spin);

        float flaps = aircraft.getFlapsProgress(partialTick) * 15.0F;
        poser.x(setup.bone(AircraftDefinition.Bone.FLAP_LEFT), flaps);
        poser.x(setup.bone(AircraftDefinition.Bone.FLAP_RIGHT), flaps);

        float bay = aircraft.getBayProgress(partialTick) * setup.bayTravel() - setup.bayRest();

        for (int pair = 1; pair <= VehicleChassis.BAY_PAIRS; pair++) {
            poser.z(setup.bone(VehicleChassis.bayDoor(false, pair)), bay);
            poser.z(setup.bone(VehicleChassis.bayDoor(true, pair)), -bay);
        }

        float ramp = aircraft.getRampProgress(partialTick) * setup.rampTravel();
        poser.x(setup.bone(VehicleChassis.RAMP), ramp);
        poser.x(setup.bone(VehicleChassis.RAMP_DOOR), -ramp);

        float sweep = aircraft.getWingSweep(partialTick);
        poser.sweep(setup.bone(AircraftDefinition.Bone.WING_LEFT), sweep);
        poser.sweep(setup.bone(AircraftDefinition.Bone.WING_RIGHT), sweep);

        float nozzle = aircraft.getVtolProgress(partialTick) * VehicleChassis.NOZZLE_TRAVEL - setup.nozzleRest();

        for (String role : new String[] {AircraftDefinition.Bone.NOZZLE, AircraftDefinition.Bone.NOZZLE_LEFT,
                AircraftDefinition.Bone.NOZZLE_RIGHT, AircraftDefinition.Bone.NOZZLE_LEFT_2,
                AircraftDefinition.Bone.NOZZLE_RIGHT_2}) {
            poser.x(setup.bone(role), nozzle);
        }

        float rotor = aircraft.getRotorAngle(partialTick);
        poser.y(setup.bone(AircraftDefinition.Bone.ROTOR), rotor);
        poser.x(setup.bone(AircraftDefinition.Bone.TAIL_ROTOR), aircraft.getTailRotorAngle(partialTick));

        for (String propeller : setup.propellers()) {
            if ("y".equalsIgnoreCase(setup.propellerAxis())) {
                poser.y(propeller, rotor);
            } else {
                poser.z(propeller, rotor);
            }
        }

        for (int index = 0; index < aircraft.getStats().stations().size(); index++) {
            AircraftDefinition.Station station = aircraft.getStats().stations().get(index);

            if (!station.animated()) {
                continue;
            }

            float swing = Mth.degreesDifference(station.bearing(), aircraft.getStations().yawOf(index));

            for (String bone : station.bone()) {
                poser.turnAboutY(bone, -swing);
            }

            for (String bone : station.elevates()) {
                poser.turnAboutX(bone, aircraft.getStations().pitchOf(index));
            }
        }
    }

    public static void vehicle(BonePoser poser, GroundVehicleEntity vehicle, float partialTick) {
        GroundVehicleDefinition stats = vehicle.getStats();
        VehicleChassis.Model setup = stats.model();
        float yaw = -vehicle.getTurretYaw(partialTick);
        float pitch = vehicle.getGunPitch(partialTick);

        poser.turnAboutY(setup.bone(GroundVehicleDefinition.Bone.TURRET), yaw);
        poser.turnAboutX(setup.bone(GroundVehicleDefinition.Bone.GUN), pitch);
        poser.turnAboutX(setup.bone(GroundVehicleDefinition.Bone.MANTLET), pitch);
        poser.turnAboutX(setup.bone(GroundVehicleDefinition.Bone.MG), pitch);
        poser.slide(setup.bone(GroundVehicleDefinition.Bone.GUN), vehicle.getRecoil(partialTick)
                * stats.armament().recoil() * 16.0F / Math.max(setup.scale(), 0.01F));

        for (String turret : setup.slavedTurrets()) {
            poser.turnAboutY(turret, yaw);
            poser.turnAboutX(turret, pitch);
        }

        for (int index = 0; index < stats.turrets().size() && index < vehicle.getTurrets().count(); index++) {
            GroundVehicleDefinition.Station station = stats.turrets().get(index);

            poser.turnAboutY(station.bone(),
                    -Mth.wrapDegrees(vehicle.getTurrets().yawOf(index, partialTick) - station.rest()));
            poser.elevate(station.elevates(), vehicle.getTurrets().pitchOf(index, partialTick));
        }

        for (String wheel : setup.roadWheels()) {
            BbModelRenderer.Bone bone = poser.model.named().get(wheel);

            if (bone != null) {
                boolean right = sign(bone.pivot.x) * sign(intoMachine(bone, new Vector3f(1, 0, 0)).x) > 0.0F;
                poser.turnAboutX(wheel, -vehicle.getWheelAngle(partialTick, right));
            }
        }

        // Each road wheel down to the ground under it (GroundVehicleModel.plant on 1.21.1).
        WheelGround ground = WheelGround.update(poser.model, vehicle);
        Ride ride = vehicle.getRide(partialTick);
        float travel = stats.suspension().travel();
        float scale = Math.max(setup.scale(), 0.01F);

        for (String wheel : setup.roadWheels()) {
            BbModelRenderer.Bone bone = poser.model.named().get(wheel);

            if (bone == null) {
                continue;
            }

            float lift = 0.0F;

            if (travel > 0.0F && !ride.isLevel()) {
                Vector3f centre = BakedGeometry.centreOf(bone);
                float stop = travel / scale;
                lift = Mth.clamp(ride.liftOf(centre.x(), centre.z(), setup.scale()), -stop, stop);
            }

            float reach = WheelGround.reachOf(travel) / scale;
            float shift = Mth.clamp(ground.liftOf(wheel, partialTick) - lift, -reach, reach);
            poser.change(bone).move.y = shift * BakedGeometry.UNITS;
        }

        for (String wheel : setup.steeredWheels()) {
            poser.turnAboutY(wheel, -vehicle.getSteerAngle(partialTick));
        }

        for (String spinner : setup.propellers()) {
            if ("y".equalsIgnoreCase(setup.propellerAxis())) {
                poser.y(spinner, vehicle.getSpin(partialTick));
            } else {
                poser.z(spinner, vehicle.getSpin(partialTick));
            }
        }

        // shortcut: no deflectors, shuttles or wires here (CarrierEffects is not ported to 26.1)
        if (vehicle.isCarrier()) {
            for (int i = 0; i < CarrierLayout.ELEVATORS.length; i++) {
                BbModelRenderer.Bone lift = poser.model.named().get("Elevator" + (i + 1));

                if (lift != null) {
                    poser.change(lift).move.y = -vehicle.getElevatorDrop(i, partialTick) * 16.0F;
                }
            }
        }
    }

    /** A cruise missile's folded wings open a few ticks after it leaves the rack (FoldingWings on 1.21.1). */
    static void wings(BonePoser poser, float flightTime) {
        float open = 50.0F * Mth.clamp((flightTime - 4.0F) / 6.0F, 0.0F, 1.0F);
        poser.y("wing_fold_right", open);
        poser.y("wing_fold_left", -open);
    }

    private Change change(BbModelRenderer.Bone bone) {
        return this.changes.computeIfAbsent(bone, any -> new Change());
    }

    private void x(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            change(bone).turn.x = degrees;
        }
    }

    private void y(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            change(bone).turn.y = degrees;
        }
    }

    private void z(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            change(bone).turn.z = degrees;
        }
    }

    /** About the machine's own sideways axis, whichever way the model's parents have turned the bone's. */
    private void turnAboutX(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            Vector3f axis = new Vector3f(1, 0, 0).rotateY(bone.rest.y * Mth.DEG_TO_RAD)
                    .rotateZ(bone.rest.z * Mth.DEG_TO_RAD);
            change(bone).turn.x = sign(intoMachine(bone, axis).x) * degrees;
        }
    }

    private void turnAboutY(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            Vector3f axis = new Vector3f(0, 1, 0).rotateZ(bone.rest.z * Mth.DEG_TO_RAD);
            change(bone).turn.y = sign(intoMachine(bone, axis).y) * degrees;
        }
    }

    /** A station's gun built pointing sideways elevates about z. */
    private void elevate(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone == null) {
            return;
        }

        // Walks every corner of the gun, and a ship has dozens of stations: once per model, not once per frame.
        if (bone.bore == null) {
            Vector3f low = new Vector3f(Float.MAX_VALUE);
            Vector3f high = new Vector3f(-Float.MAX_VALUE);
            reach(bone, low, high);
            bone.bore = low.add(high).mul(0.5F).sub(bone.pivot);
        }

        Vector3f bore = bone.bore;

        if (Math.abs(bore.z) >= Math.abs(bore.x)) {
            turnAboutX(name, degrees);
        } else {
            change(bone).turn.z = sign(bore.x) * degrees;
        }
    }

    private static void reach(BbModelRenderer.Bone bone, Vector3f low, Vector3f high) {
        bone.quads.forEach(quad -> {
            for (Vector3f corner : quad.at()) {
                low.min(corner);
                high.max(corner);
            }
        });
        bone.children.forEach(child -> reach(child, low, high));
    }

    private void sweep(String name, float degrees) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            change(bone).turn.y = -sign(bone.pivot.x) * sign(intoMachine(bone, new Vector3f(0, 0, 1)).z) * degrees;
        }
    }

    private void slide(String name, float units) {
        BbModelRenderer.Bone bone = this.model.named().get(name);

        if (bone != null) {
            change(bone).move.z = sign(intoMachine(bone, new Vector3f(0, 0, 1)).z) * units;
        }
    }

    /** The bones of one of the file's animations as they stand {@code time} seconds into it. */
    private void play(JsonObject animation, float time) {
        for (var animator : animation.getAsJsonObject("animators").entrySet()) {
            JsonObject keys = animator.getValue().getAsJsonObject();
            BbModelRenderer.Bone bone = keys.has("name")
                    ? this.model.named().get(keys.get("name").getAsString()) : null;

            if (bone == null || !keys.has("keyframes")) {
                continue;
            }

            Vector3f turn = sample(keys, "rotation", time);
            Vector3f move = sample(keys, "position", time);

            // Blockbench writes a rotation about x or y with the opposite sign to the bone's own.
            if (turn != null) {
                change(bone).turn.set(-turn.x, -turn.y, turn.z);
            }

            if (move != null) {
                change(bone).move.set(move);
            }
        }
    }

    private static Vector3f sample(JsonObject animator, String channel, float time) {
        JsonObject before = null;
        JsonObject after = null;

        for (JsonElement element : animator.getAsJsonArray("keyframes")) {
            JsonObject key = element.getAsJsonObject();

            if (!channel.equals(key.get("channel").getAsString())) {
                continue;
            }

            float at = key.get("time").getAsFloat();

            if (at <= time && (before == null || at > before.get("time").getAsFloat())) {
                before = key;
            }

            if (at >= time && (after == null || at < after.get("time").getAsFloat())) {
                after = key;
            }
        }

        if (before == null || after == null) {
            JsonObject only = before == null ? after : before;
            return only == null ? null : point(only);
        }

        float from = before.get("time").getAsFloat();
        float span = after.get("time").getAsFloat() - from;

        return point(before).lerp(point(after), span <= 0.0F ? 0.0F : (time - from) / span);
    }

    private static Vector3f point(JsonObject key) {
        JsonObject point = key.getAsJsonArray("data_points").get(0).getAsJsonObject();
        return new Vector3f(number(point, "x"), number(point, "y"), number(point, "z"));
    }

    private static float number(JsonObject point, String axis) {
        try {
            return point.has(axis) ? Float.parseFloat(point.get(axis).getAsString().trim()) : 0.0F;
        } catch (NumberFormatException molang) {
            return 0.0F;
        }
    }

    private static Vector3f intoMachine(BbModelRenderer.Bone bone, Vector3f axis) {
        for (BbModelRenderer.Bone up = bone.parent; up != null; up = up.parent) {
            axis.rotateX(up.rest.x * Mth.DEG_TO_RAD).rotateY(up.rest.y * Mth.DEG_TO_RAD)
                    .rotateZ(up.rest.z * Mth.DEG_TO_RAD);
        }

        return axis;
    }

    private static float sign(float of) {
        return of < 0.0F ? -1.0F : 1.0F;
    }

    private static float deflection(float ratePerTick, float maxRatePerTick, float travelDegrees) {
        return maxRatePerTick <= 0.0F ? 0.0F
                : Mth.clamp(ratePerTick / maxRatePerTick, -1.0F, 1.0F) * travelDegrees;
    }
}
