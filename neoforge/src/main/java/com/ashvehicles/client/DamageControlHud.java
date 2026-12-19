package com.ashvehicles.client;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.entity.DamageControl;
import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.network.DamageControlPayload;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * ダメージコントロールのキーと、火災・消火・修理の表示。乗っている機体なら地上でも空でも同じ。
 *
 * <p>何をするか（消火・修理・取り消し）はサーバーが決める（{@code entity/DamageControl}）。ここは押されたと伝え、
 * 同期された「燃えているか」「作業の残り」を画面下の中央に描くだけ。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class DamageControlHud {
    private static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath(AshVehicles.MODID, "damage_control");

    private static final int FIRE = 0xFFFF5A1E;
    private static final int WORK = 0xFFE8E8E8;
    private static final int HINT = 0xFFB0B0B0;
    private static final int BAR_WIDTH = 120;

    private DamageControlHud() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean asked = false;

        while (ModKeyMappings.DAMAGE_CONTROL.consumeClick()) {
            asked = true;
        }

        if (asked && minecraft.player != null && minecraft.screen == null
                && minecraft.player.getVehicle() instanceof VehicleEntityBase) {
            PacketDistributor.sendToServer(DamageControlPayload.INSTANCE);
        }
    }

    @SubscribeEvent
    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.CROSSHAIR, ID, DamageControlHud::draw);
    }

    private static void draw(GuiGraphics graphics, DeltaTracker delta) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.player == null || minecraft.options.hideGui
                || !(minecraft.player.getVehicle() instanceof VehicleEntityBase machine) || machine.isWrecked()) {
            return;
        }

        Font font = minecraft.font;
        int centre = graphics.guiWidth() / 2;
        int y = graphics.guiHeight() - 82;
        Component key = ModKeyMappings.DAMAGE_CONTROL.getTranslatedKeyMessage();
        DamageControl.Kind kind = machine.getDamageControlKind();

        if (machine.isBurning()) {
            // 点滅。燃えていることは視野の端で気付けなければ意味が無い。
            boolean on = (minecraft.level.getGameTime() / 5) % 2 == 0;
            Component fire = Component.translatable("hud.ashvehicles.fire");

            if (on || kind == DamageControl.Kind.EXTINGUISH) {
                graphics.drawString(font, fire, centre - font.width(fire) / 2, y, FIRE, true);
            }

            y += 11;
        }

        if (kind != DamageControl.Kind.NONE) {
            int total = Math.max(1, machine.getDamageControlTotal());
            int left = machine.getDamageControlTicks();
            float done = 1.0F - Math.min(1.0F, left / (float) total);
            Component label = Component.translatable(kind == DamageControl.Kind.EXTINGUISH
                    ? "hud.ashvehicles.extinguishing" : "hud.ashvehicles.repairing",
                    String.format("%.0f", Math.ceil(left / 20.0)));

            graphics.drawString(font, label, centre - font.width(label) / 2, y, WORK, true);
            y += 10;

            int x0 = centre - BAR_WIDTH / 2;

            graphics.fill(x0 - 1, y - 1, x0 + BAR_WIDTH + 1, y + 4, 0x90000000);
            graphics.fill(x0, y, x0 + (int) (BAR_WIDTH * done), y + 3,
                    kind == DamageControl.Kind.EXTINGUISH ? 0xFF4FA3FF : 0xFF7CD957);

            return;
        }

        Component hint = null;

        if (machine.isBurning()) {
            hint = Component.translatable("hud.ashvehicles.press_to_extinguish", key);
        } else if (machine.needsRepair() && machine.isStationary()) {
            hint = Component.translatable("hud.ashvehicles.press_to_repair", key);
        }

        if (hint != null) {
            graphics.drawString(font, hint, centre - font.width(hint) / 2, y, HINT, true);
        }
    }
}
