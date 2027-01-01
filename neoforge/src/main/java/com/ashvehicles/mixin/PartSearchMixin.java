package com.ashvehicles.mixin;

import java.util.Collection;

import com.ashvehicles.entity.PartSearch;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.entity.PartEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** エンティティ検索が世界中のパーツを舐めるのをやめさせる。{@link PartSearch} 参照。 */
@Mixin(Level.class)
public abstract class PartSearchMixin {
    @Unique
    private PartSearch ashvehicles$parts;

    @WrapOperation(method = "getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;"
            + "Ljava/util/function/Predicate;)Ljava/util/List;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getPartEntities()Ljava/util/Collection;"))
    private Collection<PartEntity<?>> ashvehicles$onlyNearParts(Level level,
            Operation<Collection<PartEntity<?>>> original, @Local(argsOnly = true) AABB box) {
        this.ashvehicles$parts = PartSearch.of(this.ashvehicles$parts, level, original.call(level));

        return this.ashvehicles$parts.near(box);
    }

    @WrapOperation(method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;"
            + "Ljava/util/function/Predicate;Ljava/util/List;I)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getPartEntities()Ljava/util/Collection;"))
    private Collection<PartEntity<?>> ashvehicles$onlyNearPartsOfType(Level level,
            Operation<Collection<PartEntity<?>>> original, @Local(argsOnly = true) AABB box,
            @Local(argsOnly = true) EntityTypeTest<?, ?> type) {
        this.ashvehicles$parts = PartSearch.of(this.ashvehicles$parts, level, original.call(level));

        return this.ashvehicles$parts.near(box, type);
    }
}
