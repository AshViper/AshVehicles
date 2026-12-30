package com.ashvehicles.compat.jei;

import java.util.List;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.client.CreativeTabHeadings;
import com.ashvehicles.data.Nations;
import com.ashvehicles.crafting.VehicleWorkbenchRecipe;
import com.ashvehicles.registry.ModBlocks;
import com.ashvehicles.registry.ModRecipes;

import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.registration.IRecipeCatalystRegistration;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeHolder;

/**
 * JEI に工廠の頁を足す。
 *
 * <p>このクラスを読み込むのは JEI だけだ（{@link JeiPlugin} を探すのが JEI 自身）。だから JEI が
 * 無い環境ではここは一度も触られず、MOD 側も JEI があるかを問い合わせない。
 */
@JeiPlugin
public class AshVehiclesJeiPlugin implements IModPlugin {
    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "jei");

    /**
     * 単一 jar では NeoForge の JEI が Forge 版（{@code com.ashvehicles_forge}、SRG 名）も拾い、呼ぶと落ちる。
     * 生成で投げれば JEI はその 1 つを読み飛ばす。
     */
    public AshVehiclesJeiPlugin() {
        if (!getClass().getName().contains("_forge")) {
            return;
        }

        try {
            Class.forName("net.neo" + "forged.fml.ModList", false, getClass().getClassLoader());
        } catch (ClassNotFoundException notNeoForge) {
            return;
        }

        throw new IllegalStateException("Forge 1.20.1 の JEI プラグインは NeoForge では使わない");
    }

    @Override
    public ResourceLocation getPluginUid() {
        return UID;
    }

    @Override
    public void registerCategories(IRecipeCategoryRegistration registration) {
        registration.addRecipeCategories(new VehicleWorkbenchCategory(registration.getJeiHelpers().getGuiHelper()));
    }

    /**
     * 世界のレシピ帳から工廠の型のものを全部。JEI が読み直すのはワールドに入った後なので、
     * ここでは既にサーバーから送られたレシピが揃っている。
     */
    @Override
    public void registerRecipes(IRecipeRegistration registration) {
        ClientLevel level = Minecraft.getInstance().level;

        if (level == null) {
            return;
        }

        List<RecipeHolder<VehicleWorkbenchRecipe>> recipes =
                level.getRecipeManager().getAllRecipesFor(ModRecipes.VEHICLE_CRAFTING_TYPE.get());

        registration.addRecipes(VehicleWorkbenchCategory.TYPE, recipes);
    }

    /**
     * 工廠を、工廠でしか作れないものの「道具」として出す。JEI で機体を引いたとき、どこで作るのかが
     * 出来上がりの隣に並ぶように。
     *
     * <p>材料を盤面へ移す「＋」は無い。工廠に盤面が無いので移す先が無く、持っていればボタンが押せる。
     */
    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration registration) {
        registration.addRecipeCatalyst(ModBlocks.VEHICLE_WORKBENCH.get(), VehicleWorkbenchCategory.TYPE);
    }

    /** しおり欄がクリエイティブ画面の左の国ボタンに重ならないように場所を空けさせる。 */
    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiContainerHandler(CreativeModeInventoryScreen.class, new IGuiContainerHandler<>() {
            @Override
            public List<Rect2i> getGuiExtraAreas(CreativeModeInventoryScreen screen) {
                return CreativeTabHeadings.showsOurTab(screen)
                        ? List.of(new Rect2i(screen.getGuiLeft() - CreativeTabHeadings.BUTTON_WIDTH - 2,
                                screen.getGuiTop(), CreativeTabHeadings.BUTTON_WIDTH,
                                (Nations.ORDER.size() + 1) * CreativeTabHeadings.BUTTON_HEIGHT))
                        : List.of();
            }
        });
    }
}
