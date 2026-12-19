package com.ashvehicles.item;

import java.util.List;
import java.util.function.Supplier;

import com.ashvehicles.data.Definitions;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.vehicle.GroundVehicleDefinition;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;

/** 登録時に紐づけられた地上車両を、クリックしたブロックの上へプレイヤー向きで設置する。 */
public class GroundVehicleItem extends VehicleItem<GroundVehicleEntity> {
    /** 荷台に置くときの向きの刻み（度）。真っ直ぐ前と真後ろを狙わずに出せる細かさ。 */
    private static final float BED_YAW_STEP = 15.0F;

    public GroundVehicleItem(Supplier<? extends EntityType<? extends GroundVehicleEntity>> type,
            Properties properties) {
        super(type, properties);
    }

    /**
     * 艦は浮くのでボートと同じく水面へ進水させ、戦車は地面に乗るのでクリックしたブロックへ置く。どちら
     * かは、他の全情報と同じファイルから来る。
     */
    @Override
    protected boolean floatsOnWater() {
        return Definitions.VEHICLES.get(this.vehicle()).isShip();
    }

    /**
     * 置いた向きのまま水平。ただし水平でいるのは一瞬で、最初の tick が履帯の下の地面を読み、車体を実際
     * の地形に沿って寝かせる。
     */
    @Override
    protected void point(GroundVehicleEntity vehicle, float yaw) {
        vehicle.snapAttitude(yaw, 0.0F, 0.0F);
    }

    /**
     * 据え置きの砲架をトラックの荷台へ積む。場所はプレイヤーが見ている床の上、向きはプレイヤーの向き
     * （{@value #BED_YAW_STEP} 度刻み）。砲架でなければ何もせず、クリックは普通の乗車へ流れる。
     */
    public InteractionResult loadOntoBed(GroundVehicleEntity truck, Player player, ItemStack held) {
        if (!(truck.level() instanceof ServerLevel level) || !Definitions.VEHICLES.get(this.vehicle()).isEmplacement()) {
            return InteractionResult.PASS;
        }

        Vec3 spot = truck.bedSpot(player);

        if (truck.bedOccupiedAt(spot)) {
            player.displayClientMessage(Component.translatable("message.ashvehicles.bed.occupied"), true);

            return InteractionResult.FAIL;
        }

        GroundVehicleEntity vehicle = this.build(level, player, held);

        if (vehicle == null) {
            return InteractionResult.FAIL;
        }

        float yaw = Math.round(Mth.wrapDegrees(player.getYRot() - truck.getYRot()) / BED_YAW_STEP) * BED_YAW_STEP;
        Vec3 where = truck.position().add(Attitude.toWorld(truck.getAttitude(), spot));

        vehicle.moveTo(where.x, where.y, where.z, truck.getYRot() + yaw, 0.0F);
        this.point(vehicle, truck.getYRot() + yaw);
        vehicle.setHoldOffset(spot);
        vehicle.setHoldYaw(yaw);
        level.addFreshEntity(vehicle);

        if (!vehicle.startRiding(truck, true)) {
            vehicle.discard();

            return InteractionResult.FAIL;
        }

        level.gameEvent(player, GameEvent.ENTITY_PLACE, truck.blockPosition());
        held.consume(1, player);

        return InteractionResult.CONSUME;
    }

    @Override
    protected void specs(List<Component> lines) {
        if (!Definitions.VEHICLES.has(this.vehicle())) {
            return;
        }

        GroundVehicleDefinition definition = Definitions.VEHICLES.get(this.vehicle());
        GroundVehicleDefinition.Hull hull = definition.hull();

        // 最高速度 0 は固定砲座。0 km/h と書くより行が無い方が正直だ。
        if (definition.powertrain().maxSpeed() > 0.0F) {
            spec(lines, "top_speed", Math.round(definition.powertrain().maxSpeed() * BLOCKS_PER_TICK_TO_KMH));
        }

        spec(lines, "health", Math.round(hull.health()));

        if (hull.armour() > 0.0F) {
            spec(lines, "armour", Math.round(hull.armour()));
        }

        if (hull.mass() > 0.0F) {
            spec(lines, "mass", Math.round(hull.mass()));
        }

        spec(lines, "seats", hull.seats().size());

        definition.armament().main().ifPresent(gun -> spec(lines, "main_gun", weaponName(gun)));
        definition.coaxial().gun().ifPresent(gun -> spec(lines, "coaxial", weaponName(gun)));
        definition.launcher().missile().ifPresent(missile -> spec(lines, "launcher", weaponName(missile)));

        // 度/tick を度/秒へ。
        if (definition.turret().traverseRate() > 0.0F) {
            spec(lines, "traverse", Math.round(definition.turret().traverseRate() * 20.0F));
        }
    }

    private static Component weaponName(ResourceLocation weapon) {
        return Component.translatable("item." + weapon.getNamespace() + "." + weapon.getPath());
    }
}
