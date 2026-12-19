package com.ashvehicles.compat.item;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.crafting.Ingredient;

/** 1.21.1's armor material record, answering 1.20.1's interface. */
public record ArmorMaterial(Map<ArmorItem.Type, Integer> defense, int enchantmentValue, SoundEvent equipSound,
        Supplier<Ingredient> repairIngredient, List<ArmorMaterial.Layer> layers, float toughness,
        float knockbackResistance) implements net.minecraft.world.item.ArmorMaterial {
    /** 1.20.1 has no armor material registry; DeferredRegister builds these on first use. */
    public static final ResourceKey<Registry<ArmorMaterial>> KEY = null;

    public record Layer(ResourceLocation id) {
    }

    @Override
    public int getDurabilityForType(ArmorItem.Type type) {
        return 0;
    }

    @Override
    public int getDefenseForType(ArmorItem.Type type) {
        return this.defense.getOrDefault(type, 0);
    }

    @Override
    public int getEnchantmentValue() {
        return this.enchantmentValue;
    }

    @Override
    public SoundEvent getEquipSound() {
        return this.equipSound;
    }

    @Override
    public Ingredient getRepairIngredient() {
        return this.repairIngredient.get();
    }

    /** "ashvehicles:hmd" reads textures/models/armor/hmd_layer_1.png, the same file 1.21.1 uses. */
    @Override
    public String getName() {
        return this.layers.get(0).id().toString();
    }

    @Override
    public float getToughness() {
        return this.toughness;
    }

    @Override
    public float getKnockbackResistance() {
        return this.knockbackResistance;
    }
}
