package com.ashvehicles.crafting;

import java.util.ArrayList;
import java.util.List;

import com.ashvehicles.compat.crafting.SizedIngredient;
import com.ashvehicles.registry.ModRecipes;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.GsonHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;

/** Forge 1.20.1 version of the workbench recipe; the JSON keys are the same as on 1.21.1. */
public class VehicleWorkbenchRecipe implements Recipe<MaterialPool> {
    private final ResourceLocation id;
    private final String group;
    private final WorkbenchTab tab;
    private final TechNode tree;
    private final List<SizedIngredient> materials;
    private final ItemStack result;

    public VehicleWorkbenchRecipe(ResourceLocation id, String group, WorkbenchTab tab, TechNode tree,
            List<SizedIngredient> materials, ItemStack result) {
        this.id = id;
        this.group = group;
        this.tab = tab;
        this.tree = tree;
        this.materials = List.copyOf(materials);
        this.result = result;
    }

    @Override
    public ResourceLocation getId() {
        return this.id;
    }

    @Override
    public RecipeType<?> getType() {
        return ModRecipes.VEHICLE_CRAFTING_TYPE.get();
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return ModRecipes.VEHICLE_CRAFTING_SERIALIZER.get();
    }

    @Override
    public String getGroup() {
        return this.group;
    }

    /** どの棚に載るか。画面のタブはこれで分ける。 */
    public TechNode tree() {
        return this.tree;
    }

    public WorkbenchTab tab() {
        return this.tab;
    }

    /** 必要な素材と数。画面もこの順に並べる。 */
    public List<SizedIngredient> materials() {
        return this.materials;
    }

    /**
     * 出来上がる物。{@link #getResultItem} と同じだが、レジストリを1つも見ないので、世界の外——
     * 画面やレシピ表示 MOD の頁を組み立てるところ——からも呼べる。
     */
    public ItemStack result() {
        return this.result;
    }

    @Override
    public boolean matches(MaterialPool pool, Level level) {
        return pool.has(this.materials);
    }

    @Override
    public ItemStack assemble(MaterialPool pool, RegistryAccess registries) {
        return this.result.copy();
    }

    @Override
    public ItemStack getResultItem(RegistryAccess registries) {
        return this.result;
    }

    @Override
    public NonNullList<Ingredient> getIngredients() {
        NonNullList<Ingredient> ingredients = NonNullList.createWithCapacity(this.materials.size());

        this.materials.forEach(material -> ingredients.add(material.ingredient()));

        return ingredients;
    }

    /** 盤面が無いので、盤面の広さは関係しない。 */
    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return true;
    }

    @Override
    public boolean isIncomplete() {
        return this.materials.isEmpty()
                || this.materials.stream().anyMatch(material -> material.ingredient().getItems().length == 0);
    }

    /**
     * 読み書き。素材は {@code {"item": ..., "count": n}} の並び。
     *
     * <p>{@code "tab"} は省ける。省いた図面は機体の棚に載る——棚が無かった頃に書かれた図面を、
     * 1枚残らず書き直させないため。
     */
    public static class Serializer implements RecipeSerializer<VehicleWorkbenchRecipe> {
        @Override
        public VehicleWorkbenchRecipe fromJson(ResourceLocation id, JsonObject json) {
            List<SizedIngredient> materials = new ArrayList<>();

            for (JsonElement material : GsonHelper.getAsJsonArray(json, "materials")) {
                materials.add(SizedIngredient.fromJson(material.getAsJsonObject()));
            }

            String tab = GsonHelper.getAsString(json, "tab", WorkbenchTab.VEHICLE.getSerializedName());
            return new VehicleWorkbenchRecipe(id, GsonHelper.getAsString(json, "group", ""), WorkbenchTab.byName(tab),
                    json.has("tree") ? TechNode.CODEC.parse(com.mojang.serialization.JsonOps.INSTANCE, json.get("tree"))
                            .result().orElseThrow() : TechNode.NONE,
                    materials, ShapedRecipe.itemStackFromJson(GsonHelper.getAsJsonObject(json, "result")));
        }

        @Override
        public VehicleWorkbenchRecipe fromNetwork(ResourceLocation id, FriendlyByteBuf buf) {
            String group = buf.readUtf();
            WorkbenchTab tab = WorkbenchTab.byName(buf.readUtf());
            TechNode tree = new TechNode(buf.readUtf(), buf.readUtf(), buf.readVarInt(), buf.readVarInt(), buf.readUtf());
            List<SizedIngredient> materials = buf.readList(SizedIngredient::fromNetwork);
            return new VehicleWorkbenchRecipe(id, group, tab, tree, materials, buf.readItem());
        }

        @Override
        public void toNetwork(FriendlyByteBuf buf, VehicleWorkbenchRecipe recipe) {
            buf.writeUtf(recipe.group);
            buf.writeUtf(recipe.tab.getSerializedName());
            buf.writeUtf(recipe.tree.nation());
            buf.writeUtf(recipe.tree.role());
            buf.writeVarInt(recipe.tree.row());
            buf.writeVarInt(recipe.tree.rank());
            buf.writeUtf(recipe.tree.requires());
            buf.writeCollection(recipe.materials, (out, material) -> material.toNetwork(out));
            buf.writeItem(recipe.result);
        }
    }
}
