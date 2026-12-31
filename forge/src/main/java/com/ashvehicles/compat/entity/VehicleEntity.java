package com.ashvehicles.compat.entity;

import net.minecraft.core.RegistryAccess;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;

/** Forge 1.20.1 stand-in for the 1.21.1 VehicleEntity base class. */
public abstract class VehicleEntity extends Entity {
    private static final EntityDataAccessor<Integer> DATA_HURT =
            SynchedEntityData.defineId(VehicleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> DATA_HURT_DIR =
            SynchedEntityData.defineId(VehicleEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Float> DATA_DAMAGE =
            SynchedEntityData.defineId(VehicleEntity.class, EntityDataSerializers.FLOAT);

    protected VehicleEntity(EntityType<?> type, Level level) {
        super(type, level);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide || this.isRemoved()) {
            return true;
        }

        if (this.isInvulnerableTo(source)) {
            return false;
        }

        this.setHurtDir(-this.getHurtDir());
        this.setHurtTime(10);
        this.markHurt();
        this.setDamage(this.getDamage() + amount * 10.0F);
        this.gameEvent(GameEvent.ENTITY_DAMAGE, source.getEntity());
        boolean creative = source.getEntity() instanceof Player player && player.getAbilities().instabuild;

        if (!creative && this.getDamage() > 40.0F) {
            this.destroy(source);
        } else if (creative) {
            this.discard();
        }

        return true;
    }

    public void destroy(Item dropItem) {
        this.kill();

        if (this.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)) {
            ItemStack stack = new ItemStack(dropItem);

            if (this.getCustomName() != null) {
                stack.setHoverName(this.getCustomName());
            }

            this.spawnAtLocation(stack);
        }
    }

    protected void destroy(DamageSource source) {
        this.destroy(this.getDropItem());
    }

    protected abstract Item getDropItem();

    @Override
    protected void defineSynchedData() {
        this.entityData.define(DATA_HURT, 0);
        this.entityData.define(DATA_HURT_DIR, 1);
        this.entityData.define(DATA_DAMAGE, 0.0F);
    }

    public void setHurtTime(int hurtTime) {
        this.entityData.set(DATA_HURT, hurtTime);
    }

    public void setHurtDir(int hurtDir) {
        this.entityData.set(DATA_HURT_DIR, hurtDir);
    }

    public void setDamage(float damage) {
        this.entityData.set(DATA_DAMAGE, damage);
    }

    public float getDamage() {
        return this.entityData.get(DATA_DAMAGE);
    }

    public int getHurtTime() {
        return this.entityData.get(DATA_HURT);
    }

    public int getHurtDir() {
        return this.entityData.get(DATA_HURT_DIR);
    }

    // ---- Methods 1.21.1 has and 1.20.1 does not, each wired to what 1.20.1 does call ----

    public RandomSource getRandom() {
        return this.random;
    }

    public RegistryAccess registryAccess() {
        return this.level().registryAccess();
    }

    protected Vec3 getPassengerAttachmentPoint(Entity passenger, EntityDimensions dimensions, float scale) {
        return new Vec3(0.0, this.getPassengersRidingOffset(), 0.0);
    }

    /** The seats are placed against 1.21.1, where a player's own attachment point is 0.6 above the feet. */
    public Vec3 vehicleAttachmentPoint(Entity passenger) {
        return new Vec3(0.0, passenger instanceof Player ? 0.6 : -passenger.getMyRidingOffset(), 0.0);
    }

    @Override
    protected void positionRider(Entity passenger, Entity.MoveFunction move) {
        if (this.hasPassenger(passenger)) {
            Vec3 at = this.position()
                    .add(this.getPassengerAttachmentPoint(passenger, this.getDimensions(this.getPose()), 1.0F))
                    .subtract(this.vehicleAttachmentPoint(passenger));
            move.accept(passenger, at.x, at.y, at.z);
        }
    }

    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        super.lerpTo(x, y, z, yRot, xRot, steps, false);
    }

    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps, boolean teleport) {
        this.lerpTo(x, y, z, yRot, xRot, steps);
    }

    public double lerpTargetX() {
        return this.getX();
    }

    public double lerpTargetY() {
        return this.getY();
    }

    public double lerpTargetZ() {
        return this.getZ();
    }

    public float lerpTargetXRot() {
        return this.getXRot();
    }

    public float lerpTargetYRot() {
        return this.getYRot();
    }

    protected void lerpPositionAndRotationStep(int steps, double x, double y, double z, double yRot, double xRot) {
        double part = 1.0 / steps;
        this.setPos(Mth.lerp(part, this.getX(), x), Mth.lerp(part, this.getY(), y), Mth.lerp(part, this.getZ(), z));
        this.setRot(Mth.rotLerp((float) part, this.getYRot(), (float) yRot), (float) Mth.lerp(part, this.getXRot(), xRot));
    }
}
