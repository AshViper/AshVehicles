package com.ashvehicles.compat;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.Level;

/** The workbench recipes on either side: the server's own, or the ones it sent to this client. */
public final class SyncedRecipes {
    private static volatile RecipeMap received = RecipeMap.EMPTY;

    public static void receive(RecipeMap recipes) {
        received = recipes;
    }

    public static RecipeMap of(Level level) {
        return level instanceof ServerLevel server ? server.recipeAccess().recipeMap() : received;
    }

    private SyncedRecipes() {
    }
}
