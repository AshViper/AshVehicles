package com.ashvehicles.entity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.annotation.Nullable;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.entity.PartEntity;

/**
 * エンティティ検索に渡すパーツを、箱の近くの物だけに絞る。
 *
 * <p>ゲームは検索1回ごとに世界中のパーツを全部調べる。ドラゴン1匹の8個ならそれでよいが、機体が100機いれば
 * パーツは数万個、船が100隻なら40万個になり、スライム1匹の押し合いでもその全部を舐める。
 */
public final class PartSearch {
    private final long tick;
    private final int count;
    private final List<VehicleEntityBase> machines = new ArrayList<>();
    /** この MOD の物ではないパーツ。今までどおり全部渡す。 */
    private final List<PartEntity<?>> others;

    private PartSearch(@Nullable PartSearch last, Level level, Collection<? extends PartEntity<?>> all) {
        this.tick = level.getGameTime();
        this.count = all.size();

        int ours = 0;

        for (VehicleEntityBase machine : Hitboxes.machines(level)) {
            // ゲームがパーツを数えているのは、レベルから引ける間の機体だけ。
            if (level.getEntity(machine.getId()) == machine) {
                this.machines.add(machine);
                ours += machine.getParts().length;
            }
        }

        if (this.count == ours) {
            this.others = List.of();
        } else if (last != null && last.others.size() == this.count - ours
                && last.others.stream().noneMatch(part -> part.getParent().isRemoved())) {
            this.others = last.others;
        } else {
            Set<Object> known = new HashSet<>(this.machines);
            this.others = new ArrayList<>();

            for (PartEntity<?> part : all) {
                if (!known.contains(part.getParent())) {
                    this.others.add(part);
                }
            }
        }
    }

    /** {@code last} がまだ使えるならそれを、使えなければ組み直した物を返す。毎 tick 1回と、数が変わった時だけ。 */
    public static PartSearch of(@Nullable PartSearch last, Level level, Collection<? extends PartEntity<?>> all) {
        return last != null && last.tick == level.getGameTime() && last.count == all.size()
                ? last : new PartSearch(last, level, all);
    }

    /** 同じ物を、{@code type} の検索に。車両や生き物だけを探す検索に、この MOD のパーツは1つも要らない。 */
    public Collection<PartEntity<?>> near(AABB box, EntityTypeTest<?, ?> type) {
        return type.getBaseClass().isAssignableFrom(VehiclePart.class) ? this.near(box) : this.others;
    }

    /** {@code box} に触れるパーツ。他の MOD の物は触れていなくても混ざる（ゲームが後で落とす）。 */
    public Collection<PartEntity<?>> near(AABB box) {
        List<PartEntity<?>> near = this.others;

        for (VehicleEntityBase machine : this.machines) {
            List<VehiclePart> touching = machine.partsIn(box);

            if (!touching.isEmpty()) {
                if (near == this.others) {
                    near = new ArrayList<>(this.others);
                }

                near.addAll(touching);
            }
        }

        return near;
    }
}
