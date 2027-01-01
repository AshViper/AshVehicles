package com.ashvehicles.mixin;

import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

import com.ashvehicles.entity.PartSearch;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.entity.PartEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** 1.21.1 の PartSearchMixin。Forge に MixinExtras は無い。他 MOD に取られたら遅いだけなので、落とさない。 */
@Mixin(Level.class)
public abstract class PartSearchMixin {
    @Unique
    private PartSearch ashvehicles$parts;

    @Redirect(method = "getEntities(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;"
            + "Ljava/util/function/Predicate;)Ljava/util/List;",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getPartEntities()Ljava/util/Collection;",
                    remap = false), require = 0)
    private Collection<PartEntity<?>> ashvehicles$onlyNearParts(Level level, Entity except, AABB box,
            Predicate<? super Entity> predicate) {
        return this.ashvehicles$near(level, box);
    }

    @Redirect(method = "getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;"
            + "Ljava/util/function/Predicate;Ljava/util/List;I)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getPartEntities()Ljava/util/Collection;",
                    remap = false), require = 0)
    private Collection<PartEntity<?>> ashvehicles$onlyNearPartsOfType(Level level, EntityTypeTest<Entity, ?> type,
            AABB box, Predicate<?> predicate, List<?> output, int most) {
        this.ashvehicles$near(level, box);

        return this.ashvehicles$parts.near(box, type);
    }

    @Unique
    private Collection<PartEntity<?>> ashvehicles$near(Level level, AABB box) {
        this.ashvehicles$parts = PartSearch.of(this.ashvehicles$parts, level, level.getPartEntities());

        return this.ashvehicles$parts.near(box);
    }
}
