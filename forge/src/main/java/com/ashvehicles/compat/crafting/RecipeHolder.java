package com.ashvehicles.compat.crafting;

import net.minecraft.resources.ResourceLocation;

public record RecipeHolder<T>(ResourceLocation id, T value) {
}
