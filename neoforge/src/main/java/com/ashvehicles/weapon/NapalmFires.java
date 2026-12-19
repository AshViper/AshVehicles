package com.ashvehicles.weapon;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.annotation.Nullable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;
import com.ashvehicles.match.Deathmatch;
import com.ashvehicles.particle.Effects;
import com.ashvehicles.registry.ModParticles;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * 燃えている面（ナパーム、{@link WeaponDefinition.Napalm}）。サーバーのみ。
 *
 * <p>弾は着いた tick に消えるので、燃え続ける物は弾の外に要る。エンティティにしなかったのは、面の大きさ（60×20
 * ブロック）が追跡と描画の単位として大きすぎ、見た目はどのみちサーバーが粒子で出す（{@code DamageControl} の機体の
 * 火と同じ道）から。同期する状態は1つも無く、ワールドを保存しても残らない——30 秒で消える物に保存は要らない。
 *
 * <p><b>面は着いた瞬間に地形へ写し取る。</b> 2 ブロックの升ごとに、着弾点から高さ {@link #REACH} 以内の地表を
 * 高さマップから読んで持つ。崖の上や谷底へは流れない。読むのは既にある chunk だけで（{@code getChunkNow}）、
 * 無い chunk の升は捨てる——燃える面のために地形を作らせない（[[explosions-generate-chunks]]）。以後の tick では
 * ワールドに地形を訊かない。
 */
@EventBusSubscriber(modid = AshVehicles.MODID)
public final class NapalmFires {
    /** 升の一辺（ブロック）。 */
    private static final int CELL = 2;

    /** 着弾点からこの高さより上下の地表は面に入れない。 */
    private static final int REACH = 6;

    /** 中にいる物を焼く間隔（tick）。生き物の無敵時間（10 tick）と揃えてある。 */
    private static final int SCORCH_EVERY = 10;

    /** 地表からこの高さまでの物が焼かれる。低空を舐める航空機も入る。 */
    private static final double FLAME_HEIGHT = 4.0;

    /** 燃え続ける間に1回の粒子で炎を出す升の割合。 */
    private static final float FLAME_SHARE = 0.035F;

    private static final int FLAME = 0xFF7A1E;
    private static final int CORE = 0xFFB040;
    private static final int SOOT = 0x141210;

    private static final Map<ServerLevel, List<Field>> BURNING = new HashMap<>();

    private NapalmFires() {
    }

    /**
     * 撒く。弾の炸裂（{@code VehicleProjectile.burst}）から。
     *
     * @param heading 弾の速度。水平の向きが面の長手になる
     * @param source 弾の打撃。手柄はここから辿る（{@link Deathmatch#attackerOf}）
     */
    public static void spill(ServerLevel level, Vec3 where, Vec3 heading, WeaponDefinition.Napalm napalm,
            DamageSource source) {
        Vec3 along = new Vec3(heading.x, 0.0, heading.z);

        along = along.lengthSqr() < 1.0E-6 ? new Vec3(0.0, 0.0, 1.0) : along.normalize();

        Field field = new Field(level, where, along, napalm, Deathmatch.attackerOf(source));

        if (field.cells.isEmpty()) {
            return;
        }

        BURNING.computeIfAbsent(level, key -> new ArrayList<>()).add(field);
        field.ignite(level);
    }

    @SubscribeEvent
    public static void onLevelTick(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        List<Field> fields = BURNING.get(level);

        if (fields == null || fields.isEmpty()) {
            return;
        }

        for (Iterator<Field> it = fields.iterator(); it.hasNext();) {
            Field field = it.next();

            if (!field.tick(level)) {
                it.remove();
            }
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            BURNING.remove(level);
        }
    }

    /** 燃えている面1つ。 */
    private static final class Field {
        private final WeaponDefinition.Napalm napalm;
        private final Vec3 centre;
        private final Vec3 along;
        private final Vec3 across;
        private final double halfLength;
        private final double halfWidth;
        /** 升の鍵（{@link #key}）から、その升の地表（立てる高さ）。 */
        private final Map<Long, Integer> cells = new HashMap<>();
        private final List<long[]> list = new ArrayList<>();
        private final AABB bounds;
        private final int total;
        private int left;
        @Nullable
        private Entity attacker;

        Field(ServerLevel level, Vec3 where, Vec3 along, WeaponDefinition.Napalm napalm, @Nullable Entity attacker) {
            this.napalm = napalm;
            this.along = along;
            this.across = new Vec3(-along.z, 0.0, along.x);
            this.halfLength = Math.max(napalm.length(), 2.0F) * 0.5;
            this.halfWidth = Math.max(napalm.width(), 2.0F) * 0.5;
            // 缶は割れた所から前へ撒く。手前に少し、前へ大きく。
            this.centre = where.add(along.scale(this.halfLength * 0.7));
            this.total = Math.max(1, Mth.ceil(napalm.seconds() * 20.0F));
            this.left = this.total;
            this.attacker = attacker;

            int floor = Mth.floor(where.y);
            double reach = Math.max(this.halfLength, this.halfWidth) + CELL;
            int minX = Math.floorDiv(Mth.floor(this.centre.x - reach), CELL);
            int maxX = Math.floorDiv(Mth.floor(this.centre.x + reach), CELL);
            int minZ = Math.floorDiv(Mth.floor(this.centre.z - reach), CELL);
            int maxZ = Math.floorDiv(Mth.floor(this.centre.z + reach), CELL);
            int lowest = Integer.MAX_VALUE;
            int highest = Integer.MIN_VALUE;

            for (int cx = minX; cx <= maxX; cx++) {
                for (int cz = minZ; cz <= maxZ; cz++) {
                    double x = cx * CELL + CELL * 0.5;
                    double z = cz * CELL + CELL * 0.5;

                    if (!this.inside(x, z)) {
                        continue;
                    }

                    LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(Mth.floor(x)),
                            SectionPos.blockToSectionCoord(Mth.floor(z)));

                    if (chunk == null) {
                        continue;
                    }

                    // 地表の上の、立てる高さ。水面も入る——燃料は水に浮いて燃える。
                    int surface = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z)) + 1;

                    if (Math.abs(surface - floor) > REACH) {
                        continue;
                    }

                    this.cells.put(key(cx, cz), surface);
                    this.list.add(new long[] {cx, cz, surface});
                    lowest = Math.min(lowest, surface);
                    highest = Math.max(highest, surface);
                }
            }

            this.bounds = this.cells.isEmpty() ? new AABB(where, where)
                    : new AABB(this.centre.x - reach, lowest - 1.0, this.centre.z - reach,
                            this.centre.x + reach, highest + FLAME_HEIGHT + 1.0, this.centre.z + reach);
        }

        private static long key(int cx, int cz) {
            return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
        }

        /** 水平に、楕円の中か。 */
        private boolean inside(double x, double z) {
            double dx = x - this.centre.x;
            double dz = z - this.centre.z;
            double u = (dx * this.along.x + dz * this.along.z) / this.halfLength;
            double v = (dx * this.across.x + dz * this.across.z) / this.halfWidth;

            return u * u + v * v <= 1.0;
        }

        /** その点の真下の升の地表。面の外なら null。 */
        @Nullable
        private Integer surfaceAt(double x, double z) {
            return this.cells.get(key(Math.floorDiv(Mth.floor(x), CELL), Math.floorDiv(Mth.floor(z), CELL)));
        }

        /** 着いた瞬間。前へ転がる火の壁と、燃えやすい足場の火。 */
        void ignite(ServerLevel level) {
            RandomSource random = level.getRandom();
            Vec3 at = this.centre;

            level.playSound(null, at.x, at.y, at.z, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.NEUTRAL, 6.0F,
                    0.45F);
            level.playSound(null, at.x, at.y, at.z, SoundEvents.BLAZE_SHOOT, SoundSource.NEUTRAL, 6.0F, 0.5F);
            level.playSound(null, at.x, at.y, at.z, SoundEvents.FIRECHARGE_USE, SoundSource.NEUTRAL, 6.0F, 0.6F);

            int bursts = Mth.clamp(this.list.size() / 6, 8, 60);

            for (int i = 0; i < bursts; i++) {
                long[] cell = this.list.get(random.nextInt(this.list.size()));
                Vec3 point = new Vec3(cell[0] * CELL + CELL * 0.5, cell[2] + 1.0, cell[1] * CELL + CELL * 0.5);

                Effects.send(level, point, ModParticles.BLAST.get().of(CORE, 2.4F + random.nextFloat() * 1.6F), 2,
                        1.2, 0.12);
                Effects.send(level, point.add(0.0, 2.0, 0.0), ModParticles.BLAST_SMOKE.get().of(SOOT, 3.0F), 1, 1.5,
                        0.08);
            }

            if (this.napalm.cover() <= 0.0F) {
                return;
            }

            for (long[] cell : this.list) {
                for (int dx = 0; dx < CELL; dx++) {
                    for (int dz = 0; dz < CELL; dz++) {
                        if (random.nextFloat() > this.napalm.cover()) {
                            continue;
                        }

                        BlockPos pos = new BlockPos((int) cell[0] * CELL + dx, (int) cell[2], (int) cell[1] * CELL + dz);

                        if (level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()),
                                SectionPos.blockToSectionCoord(pos.getZ())) == null) {
                            continue;
                        }

                        if (level.getBlockState(pos).isAir() && BaseFireBlock.canBePlacedAt(level, pos, Direction.UP)) {
                            level.setBlockAndUpdate(pos, BaseFireBlock.getState(level, pos));
                        }
                    }
                }
            }
        }

        /** @return まだ燃えているか */
        boolean tick(ServerLevel level) {
            if (--this.left <= 0) {
                return false;
            }

            int age = this.total - this.left;
            // 最後の4分の1で火勢が落ちる。
            float strength = Mth.clamp(this.left / (this.total * 0.25F), 0.0F, 1.0F);
            RandomSource random = level.getRandom();

            if (age % 2 == 0) {
                int flames = Math.max(1, Mth.ceil(this.list.size() * FLAME_SHARE * strength));

                for (int i = 0; i < flames; i++) {
                    long[] cell = this.list.get(random.nextInt(this.list.size()));
                    Vec3 point = new Vec3(cell[0] * CELL + random.nextDouble() * CELL, cell[2] + 0.3,
                            cell[1] * CELL + random.nextDouble() * CELL);

                    Effects.send(level, point,
                            ModParticles.FIRE.get().of(FLAME, (1.0F + random.nextFloat()) * (0.5F + strength * 0.7F)),
                            2, 0.7, 0.04);
                }
            }

            if (age % 6 == 0) {
                long[] cell = this.list.get(random.nextInt(this.list.size()));
                Vec3 point = new Vec3(cell[0] * CELL + CELL * 0.5, cell[2] + 2.5, cell[1] * CELL + CELL * 0.5);

                Effects.send(level, point, ModParticles.BLAST_SMOKE.get().of(SOOT, 2.0F + strength * 2.0F), 1, 1.0,
                        0.06);
            }

            if (age % 25 == 0) {
                long[] cell = this.list.get(random.nextInt(this.list.size()));

                level.playSound(null, cell[0] * CELL + 1.0, cell[2] + 1.0, cell[1] * CELL + 1.0,
                        SoundEvents.FIRE_AMBIENT, SoundSource.NEUTRAL, 4.0F * strength + 1.0F,
                        0.5F + random.nextFloat() * 0.3F);
            }

            if (age % SCORCH_EVERY == 0) {
                this.scorch(level, strength);
            }

            return true;
        }

        /** 中にいる物を焼く。 */
        private void scorch(ServerLevel level, float strength) {
            if (this.attacker != null && this.attacker.isRemoved()) {
                this.attacker = null;
            }

            float share = SCORCH_EVERY / 20.0F * strength;
            DamageSource source = level.damageSources().source(DamageTypes.ON_FIRE, this.attacker);
            Set<VehicleEntityBase> machines = new HashSet<>();

            for (Entity entity : level.getEntities((Entity) null, this.bounds)) {
                Entity body = entity instanceof VehiclePart part ? part.getParent() : entity;

                if (body instanceof VehicleEntityBase machine) {
                    if (machines.add(machine) && this.touches(machine)) {
                        machine.scorch(this.napalm.machine() * share, source);
                    }
                } else if (entity instanceof LivingEntity living && this.touches(living)) {
                    living.igniteForSeconds(this.napalm.burn());
                    living.hurt(source, this.napalm.damage() * share);
                }
            }
        }

        /** 地表から {@link #FLAME_HEIGHT} の中に足が入っているか。機体は原点（車輪）と箱の下面で見る。 */
        private boolean touches(Entity entity) {
            Vec3 at = entity.position();
            Integer surface = this.surfaceAt(at.x, at.z);

            if (surface == null) {
                return false;
            }

            double feet = entity.getBoundingBox().minY;

            return feet >= surface - 1.5 && feet <= surface + FLAME_HEIGHT;
        }
    }
}
