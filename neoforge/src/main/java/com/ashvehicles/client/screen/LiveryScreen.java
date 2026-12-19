package com.ashvehicles.client.screen;

import java.util.List;

import org.joml.Quaternionf;

import com.ashvehicles.client.Liveries;
import com.ashvehicles.client.item.VehicleIconGeo;
import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.network.LiveryPayload;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 航空機の塗装（リバリー）の一覧。染料を持って機体を右クリックすると開く（{@code AircraftEntity.interact}）。
 *
 * <p>左に塗装の名前、右にその塗装を着せた機体の見本が回る。見本は機体アイテムの絵と同じ描き方
 * （{@link VehicleIconGeo}）で、模型が作られたままの姿に、選んでいる塗装の絵を貼る。「決定」で
 * {@link LiveryPayload} を送り、置くのはサーバー。塗装の絵の置き場所は {@link Liveries}。
 *
 * <p>ゲームは止めない。開いている間に機体が消えたり遠ざかったりしたら閉じる。
 */
public class LiveryScreen extends Screen {
    private static final int ROW = 20;
    private static final int LIST_W = 140;
    private static final int PREVIEW = 150;
    private static final int GAP = 10;
    /** 一度に並べる行の数。それより多ければホイールで送る。 */
    private static final int ROWS = 7;

    /** 見本を見下ろす角度と、1周にかける時間。 */
    private static final float ELEVATION = 22.0F * Mth.DEG_TO_RAD;
    private static final float TURN_MILLIS = 14000.0F;
    /** 見本の奥行きの位置。GUI のアイテムより手前、ツールチップより奥。 */
    private static final float DEPTH = 200.0F;

    /** 画面を閉じる距離（ブロック）。サーバーの許す距離（LiveryPayload）と同じ考え方で、箱から測る。 */
    private static final double REACH = 8.0;

    private final AircraftEntity aircraft;
    private final ResourceLocation id;
    private final List<String> liveries;
    /** 見本の倍率を1周で一定にするための、どの向きでも収まる大きさ。模型が読めなければ 0 で、見本を描かない。 */
    private final float fit;

    private String chosen;
    private int first;

    private LiveryScreen(AircraftEntity aircraft) {
        super(Component.translatable("screen.ashvehicles.livery.title"));
        this.aircraft = aircraft;
        this.id = aircraft.getAircraftId();
        this.liveries = Liveries.of(this.id);
        this.chosen = this.liveries.contains(aircraft.getLivery()) ? aircraft.getLivery()
                : AircraftEntity.STANDARD_LIVERY;
        this.first = Math.max(0, Math.min(this.liveries.indexOf(this.chosen), this.liveries.size() - ROWS));
        this.fit = fit(this.id);
    }

    /** クライアントからのみ呼ばれる。 */
    public static void open(AircraftEntity aircraft) {
        Minecraft.getInstance().setScreen(new LiveryScreen(aircraft));
    }

    /** 回しても枠からはみ出ない大きさ。30 度ごとに測った中の最大。 */
    private static float fit(ResourceLocation id) {
        float largest = 0.0F;

        try {
            for (int step = 0; step < 12; step++) {
                VehicleIconGeo.Bounds bounds = VehicleIconGeo.measure(id, view(step * 30.0F * Mth.DEG_TO_RAD));

                if (!bounds.isEmpty()) {
                    largest = Math.max(largest, bounds.across());
                }
            }
        } catch (RuntimeException missing) {
            // 模型が読めていない機体。一覧は出し、見本だけ諦める。
            return 0.0F;
        }

        return largest;
    }

    private static Quaternionf view(float yaw) {
        return new Quaternionf().rotationX(ELEVATION).rotateY(yaw);
    }

    private int left() {
        return (this.width - LIST_W - GAP - PREVIEW) / 2;
    }

    private int top() {
        return (this.height - PREVIEW) / 2;
    }

    @Override
    protected void init() {
        int left = this.left();
        int top = this.top();
        int shown = Math.min(ROWS, this.liveries.size());

        for (int row = 0; row < shown; row++) {
            String livery = this.liveries.get(this.first + row);
            Component name = Liveries.name(this.id, livery);

            if (livery.equals(this.chosen)) {
                name = Component.literal("> ").append(name).append(" <").withStyle(ChatFormatting.YELLOW);
            }

            this.addRenderableWidget(Button.builder(name, button -> this.choose(livery))
                    .bounds(left, top + 14 + row * ROW, LIST_W, ROW - 2)
                    .build());
        }

        int bottom = top + PREVIEW - ROW + 2;
        int half = (LIST_W - 4) / 2;

        this.addRenderableWidget(Button.builder(Component.translatable("screen.ashvehicles.livery.apply"),
                button -> this.apply()).bounds(left, bottom, half, ROW - 2).build());
        this.addRenderableWidget(Button.builder(Component.translatable("gui.cancel"),
                button -> this.onClose()).bounds(left + LIST_W - half, bottom, half, ROW - 2).build());
    }

    private void choose(String livery) {
        this.chosen = livery;
        this.rebuildWidgets();
    }

    private void apply() {
        if (this.minecraft != null && this.minecraft.getConnection() != null
                && !this.chosen.equals(this.aircraft.getLivery())) {
            PacketDistributor.sendToServer(new LiveryPayload(this.aircraft.getId(), this.chosen));
        }

        this.onClose();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int last = Math.max(0, this.liveries.size() - ROWS);
        int next = Mth.clamp(this.first - (int) Math.signum(scrollY), 0, last);

        if (next != this.first) {
            this.first = next;
            this.rebuildWidgets();
        }

        return true;
    }

    @Override
    public void tick() {
        Minecraft minecraft = Minecraft.getInstance();

        if (this.aircraft.isRemoved() || this.aircraft.isWrecked() || minecraft.player == null
                || (minecraft.player.getVehicle() != this.aircraft
                        && !this.aircraft.getBoundingBoxForCulling().inflate(REACH)
                                .contains(minecraft.player.getEyePosition()))) {
            this.onClose();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);

        int left = this.left();
        int top = this.top();
        int previewX = left + LIST_W + GAP;

        graphics.drawString(this.font, this.title, left, top, 0xFFFFFF);

        if (this.liveries.size() <= 1) {
            // 塗装の絵がまだ1枚も無い機体。どこへ置けば増えるかを書いておく。
            int y = top + 14 + ROW + 4;

            for (var line : this.font.split(Component.translatable("screen.ashvehicles.livery.none",
                    this.id.getNamespace(), this.id.getPath()).withStyle(ChatFormatting.GRAY), LIST_W)) {
                graphics.drawString(this.font, line, left, y, 0xAAAAAA);
                y += 10;
            }
        } else if (this.liveries.size() > ROWS) {
            graphics.drawString(this.font, (this.first + 1) + "-" + (this.first + ROWS) + " / "
                    + this.liveries.size(), left + LIST_W - 40, top, 0x888888);
        }

        graphics.fill(previewX, top, previewX + PREVIEW, top + PREVIEW, 0x60000000);
        graphics.renderOutline(previewX, top, PREVIEW, PREVIEW, 0x40FFFFFF);
        this.preview(graphics, previewX + PREVIEW / 2, top + PREVIEW / 2);
        graphics.drawCenteredString(this.font, Liveries.name(this.id, this.chosen), previewX + PREVIEW / 2,
                top + PREVIEW + 4, 0xFFFFFF);
    }

    /**
     * 選んでいる塗装を着せた機体を、枠の中央でゆっくり回して描く。倍率は {@link #fit} で1周を通して一定、
     * 中心だけを毎フレーム測り直す（向きで重心の見え方が変わるので）。
     */
    private void preview(GuiGraphics graphics, int centreX, int centreY) {
        if (this.fit <= 0.0F) {
            return;
        }

        float yaw = (float) (System.currentTimeMillis() % (long) TURN_MILLIS) / TURN_MILLIS * Mth.TWO_PI;
        Quaternionf view = view(yaw);
        VehicleIconGeo.Bounds bounds = VehicleIconGeo.measure(this.id, view);

        if (bounds.isEmpty()) {
            return;
        }

        float scale = (PREVIEW - 16) / this.fit;
        PoseStack pose = graphics.pose();

        pose.pushPose();
        pose.translate(centreX, centreY, DEPTH);
        // 模型は y が上、画面は y が下。
        pose.scale(scale, -scale, scale);
        pose.translate(-bounds.middleX(), -bounds.middleY(), -(bounds.nearest() + bounds.furthest()) * 0.5F);
        pose.mulPose(view);

        Lighting.setupForEntityInInventory();
        VehicleIconGeo.draw(pose, this.id, Liveries.texture(this.id, this.chosen), graphics.bufferSource());
        // バッチに残さず今描く。この後の文字や枠が模型の下に潜らないように。
        graphics.flush();
        Lighting.setupFor3DItems();
        pose.popPose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
