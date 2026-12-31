package com.ashvehicles.compat.crafting;

import com.google.gson.JsonObject;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

public record SizedIngredient(Ingredient ingredient, int count) {
    public boolean test(ItemStack stack) {
        return this.ingredient.test(stack) && stack.getCount() >= this.count;
    }

    public ItemStack[] getItems() {
        return java.util.Arrays.stream(this.ingredient.getItems())
                .map(stack -> stack.copyWithCount(this.count)).toArray(ItemStack[]::new);
    }

    /** The flat 1.21.1 shape: the ingredient's own keys with "count" beside them. */
    public static SizedIngredient fromJson(JsonObject json) {
        JsonObject bare = json.deepCopy();
        bare.remove("count");
        return new SizedIngredient(Ingredient.fromJson(bare), GsonHelper.getAsInt(json, "count", 1));
    }

    public static SizedIngredient fromNetwork(FriendlyByteBuf buf) {
        return new SizedIngredient(Ingredient.fromNetwork(buf), buf.readVarInt());
    }

    public void toNetwork(FriendlyByteBuf buf) {
        this.ingredient.toNetwork(buf);
        buf.writeVarInt(this.count);
    }
}
