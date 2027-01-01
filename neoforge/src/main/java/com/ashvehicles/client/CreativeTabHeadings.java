package com.ashvehicles.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import javax.annotation.Nullable;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.data.Nations;
import com.ashvehicles.registry.ModCreativeTabs;
import com.ashvehicles.registry.ModItems;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import com.ashvehicles.compat.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ContainerScreenEvent;
import net.neoforged.neoforge.client.event.RenderTooltipEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/**
 * クリエイティブタブのジャンル見出しを描き、画面の左に国で絞るボタンを並べる。
 *
 * <p>タブは1枚しか無い（{@link ModCreativeTabs}）ので、機体も兵装も弾も1本の帯に繋がっている。
 * その変わり目には横一列ぶんの仕切りアイテムが差し込まれていて、ここがその9枠の上に帯を敷き、
 * ジャンル名を1つ置く。アイテムのテクスチャ自体は透明なので、プレイヤーが見るのはこの帯だけだ。
 *
 * <p>描く場所を機体の一覧から数えて求めることはしない。クリエイティブ画面はスクロール位置に応じて
 * 45枠を詰め替えるので、今どの行に何が載っているかを知っているのは画面自身であり、それはスロットの
 * 中身として読める。<b>行の9枠すべてが同じ題を持つ仕切りである行だけ</b>を見出しと見なすので、
 * 仕切りを1つ掴んで持ち帰った者のインベントリに帯が伸びることもない。
 *
 * <p>{@link ContainerScreenEvent.Render.Foreground} に乗るのは、そこがアイテムの後・ツールチップの
 * 前だからだ。帯はアイテムの上に敷かれ、カーソルを乗せたときの説明はその上に出る。この時点の
 * {@code PoseStack} は既に画面の左上へ寄せてあるので、スロットの座標をそのまま使える。
 */
@EventBusSubscriber(modid = AshVehicles.MODID, value = Dist.CLIENT)
public final class CreativeTabHeadings {
    /** クリエイティブ画面が一度に見せる枠。5行×9列で、それ以降のスロットはホットバー。 */
    private static final int GRID = 45;

    /** スロットの縦横の間隔。バニラのクリエイティブ画面が 18px 刻みで並べる。 */
    private static final int PITCH = 18;

    /** 帯の地色。スロットの絵を隠す濃さが要る。 */
    private static final int BAR = 0xFF23232B;

    /** 帯の上端と下端。1px ずつ明暗を置くと、平らな矩形が板に見える。 */
    private static final int TOP_EDGE = 0xFF55555F;
    private static final int BOTTOM_EDGE = 0xFF121218;

    /** 題の左右へ伸ばす罫。横一列を使い切っていることがこれで読める。 */
    private static final int RULE = 0xFF55555F;

    private static final int TEXT = 0xFFEDEDF2;

    /** 罫と題の間の空き。 */
    private static final int GAP = 4;

    /**
     * 見出しを描く高さ。アイテムより手前でなければならないが、ツールチップより奥でなければならない。
     * バニラがこの画面で頁数を描くのに使うのと同じ 300。
     */
    private static final int DEPTH = 300;

    /** 国ボタン。JEI のしおり欄が避ける幅もここから読む。 */
    public static final int BUTTON_WIDTH = 24;
    public static final int BUTTON_HEIGHT = 14;

    /** 先頭が「全て」、続きは {@link Nations#ORDER} の順。 */
    private static final List<Button> NATIONS = new ArrayList<>();

    private static final int HOVER = 0xFF3A3A46;
    private static final int SELECTED = 0xFF50505E;
    private static final int ACCENT = 0xFFFFCE00;

    private static final int FLAG_WIDTH = 12;
    private static final int FLAG_HEIGHT = 8;

    /** 12x8 の国旗。{@link NationFlags} の 8x8 は右上の三角だけを見せる図柄なので、ここでは使えない。 */
    private static final Map<String, String[]> FLAGS = Map.ofEntries(
            Map.entry("us", new String[] {"bwbwbrrrrrrr", "wbwbwwwwwwww", "bwbwbrrrrrrr", "wbwbwwwwwwww",
                    "rrrrrrrrrrrr", "wwwwwwwwwwww", "rrrrrrrrrrrr", "wwwwwwwwwwww"}),
            Map.entry("ru", new String[] {"wwwwwwwwwwww", "wwwwwwwwwwww", "wwwwwwwwwwww", "bbbbbbbbbbbb",
                    "bbbbbbbbbbbb", "rrrrrrrrrrrr", "rrrrrrrrrrrr", "rrrrrrrrrrrr"}),
            Map.entry("ua", new String[] {"bbbbbbbbbbbb", "bbbbbbbbbbbb", "bbbbbbbbbbbb", "bbbbbbbbbbbb",
                    "yyyyyyyyyyyy", "yyyyyyyyyyyy", "yyyyyyyyyyyy", "yyyyyyyyyyyy"}),
            Map.entry("cn", new String[] {"rrrrryrrrrrr", "rryrrryrrrrr", "ryyyrryrrrrr", "rryrryrrrrrr",
                    "rrrrrrrrrrrr", "rrrrrrrrrrrr", "rrrrrrrrrrrr", "rrrrrrrrrrrr"}),
            Map.entry("jp", new String[] {"wwwwwwwwwwww", "wwwwwwwwwwww", "wwwwwrrwwwww", "wwwwrrrrwwww",
                    "wwwwrrrrwwww", "wwwwwrrwwwww", "wwwwwwwwwwww", "wwwwwwwwwwww"}),
            Map.entry("de", new String[] {"kkkkkkkkkkkk", "kkkkkkkkkkkk", "kkkkkkkkkkkk", "rrrrrrrrrrrr",
                    "rrrrrrrrrrrr", "yyyyyyyyyyyy", "yyyyyyyyyyyy", "yyyyyyyyyyyy"}),
            Map.entry("gb", new String[] {"wwbbwrrwbbww", "bwwbwrrwbwwb", "wwwwwrrwwwww", "rrrrrrrrrrrr",
                    "rrrrrrrrrrrr", "wwwwwrrwwwww", "bwwbwrrwbwwb", "wwbbwrrwbbww"}),
            Map.entry("fr", new String[] {"bbbbwwwwrrrr", "bbbbwwwwrrrr", "bbbbwwwwrrrr", "bbbbwwwwrrrr",
                    "bbbbwwwwrrrr", "bbbbwwwwrrrr", "bbbbwwwwrrrr", "bbbbwwwwrrrr"}),
            Map.entry("se", new String[] {"bbbyybbbbbbb", "bbbyybbbbbbb", "bbbyybbbbbbb", "yyyyyyyyyyyy",
                    "yyyyyyyyyyyy", "bbbyybbbbbbb", "bbbyybbbbbbb", "bbbyybbbbbbb"}),
            Map.entry("it", new String[] {"ggggwwwwrrrr", "ggggwwwwrrrr", "ggggwwwwrrrr", "ggggwwwwrrrr",
                    "ggggwwwwrrrr", "ggggwwwwrrrr", "ggggwwwwrrrr", "ggggwwwwrrrr"}),
            Map.entry("il", new String[] {"wwwwwwwwwwww", "bbbbbbbbbbbb", "wwwwwbbwwwww", "wwwwbwwbwwww",
                    "wwwwbwwbwwww", "wwwwwbbwwwww", "bbbbbbbbbbbb", "wwwwwwwwwwww"}));

    /** 「全て」と国ごとのボタンを画面の左に縦に並べる。今の絞り込みは押せないボタンとして見える。 */
    @SubscribeEvent
    public static void onInit(ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof CreativeModeInventoryScreen screen)) {
            return;
        }

        NATIONS.clear();
        addButton(event, screen, null);
        Nations.ORDER.forEach(nation -> addButton(event, screen, nation));
    }

    private static void addButton(ScreenEvent.Init.Post event, CreativeModeInventoryScreen screen,
            @Nullable String nation) {
        Component name = Component.translatable("itemGroup.ashvehicles.nation." + (nation == null ? "all" : nation));
        Button button = Button.builder(name, pressed -> filter(screen, nation))
                .bounds(screen.getGuiLeft() - BUTTON_WIDTH - 2, screen.getGuiTop() + NATIONS.size() * BUTTON_HEIGHT,
                        BUTTON_WIDTH, BUTTON_HEIGHT)
                .tooltip(Tooltip.create(name))
                .build();

        button.active = !Objects.equals(nation, ModCreativeTabs.nation);
        button.visible = showsOurTab(screen);
        NATIONS.add(button);
        event.addListener(button);
    }

    private static void filter(CreativeModeInventoryScreen screen, @Nullable String nation) {
        Minecraft minecraft = Minecraft.getInstance();

        ModCreativeTabs.nation = nation;
        // ModernFix は引数が前回と同じ組み立てを飛ばす。このタブは権限を見ないので、権限を変えて2回呼べば必ず作り直される。
        for (boolean permissions : new boolean[] {true, false}) {
            ModCreativeTabs.MAIN.get().buildContents(new CreativeModeTab.ItemDisplayParameters(
                    minecraft.player.connection.enabledFeatures(), permissions, minecraft.level.registryAccess()));
        }
        // 画面を組み直すと、今のタブを選び直して先頭から並べる。
        screen.init(minecraft, screen.width, screen.height);
    }

    /** 選択中のタブは非公開なので中身で見分ける。先頭が仕切りなのはこの MOD のタブだけ（検索には仕切りが出ない）。 */
    public static boolean showsOurTab(CreativeModeInventoryScreen screen) {
        List<ItemStack> items = screen.getMenu().items;

        return !items.isEmpty() && items.get(0).is(ModItems.TAB_DIVIDER.get());
    }

    @SubscribeEvent
    public static void onForeground(ContainerScreenEvent.Render.Foreground event) {
        if (!(event.getContainerScreen() instanceof CreativeModeInventoryScreen screen)) {
            return;
        }

        boolean ours = showsOurTab(screen);
        NATIONS.forEach(button -> button.visible = ours);

        AbstractContainerMenu menu = screen.getMenu();

        if (menu.slots.size() < GRID) {
            return;
        }

        GuiGraphics graphics = event.getGuiGraphics();
        Font font = Minecraft.getInstance().font;

        graphics.pose().pushPose();
        graphics.pose().translate(0.0F, 0.0F, DEPTH);

        for (int row = 0; row * ModCreativeTabs.COLUMNS < GRID; row++) {
            Component title = heading(menu, row);

            if (title != null) {
                draw(graphics, font, menu.getSlot(row * ModCreativeTabs.COLUMNS), title);
            }
        }

        if (ours) {
            for (int i = 0; i < NATIONS.size(); i++) {
                drawButton(graphics, font, NATIONS.get(i), i == 0 ? null : FLAGS.get(Nations.ORDER.get(i - 1)),
                        screen.getGuiLeft(), screen.getGuiTop());
            }
        }

        graphics.pose().popPose();
    }

    /**
     * バニラのボタンの上に、見出しの帯と同じ板と国旗を重ねる。押す・選ぶ・読み上げは下のボタンのまま。
     * 今の絞り込みは明るい板と左端の黄色い線。
     */
    private static void drawButton(GuiGraphics graphics, Font font, Button button, @Nullable String[] flag,
            int guiLeft, int guiTop) {
        int left = button.getX() - guiLeft;
        int top = button.getY() - guiTop;
        int right = left + BUTTON_WIDTH;
        int bottom = top + BUTTON_HEIGHT;
        boolean selected = !button.active;

        graphics.fill(left, top, right, bottom, selected ? SELECTED : button.isHoveredOrFocused() ? HOVER : BAR);
        graphics.fill(left, top, right, top + 1, TOP_EDGE);
        graphics.fill(left, bottom - 1, right, bottom, BOTTOM_EDGE);

        if (selected) {
            graphics.fill(left, top, left + 2, bottom, ACCENT);
        }

        if (flag == null) {
            graphics.drawString(font, button.getMessage(), (left + 2 + right - font.width(button.getMessage())) / 2,
                    top + 3, TEXT, false);
            return;
        }

        int x = left + 7;
        int y = top + 3;

        graphics.fill(x - 1, y - 1, x + FLAG_WIDTH + 1, y + FLAG_HEIGHT + 1, BOTTOM_EDGE);

        for (int row = 0; row < FLAG_HEIGHT; row++) {
            for (int column = 0; column < FLAG_WIDTH; column++) {
                graphics.fill(x + column, y + row, x + column + 1, y + row + 1, colour(flag[row].charAt(column)));
            }
        }
    }

    /** 国旗の図柄の1文字の色。 */
    static int colour(char code) {
        return switch (code) {
            case 'r' -> 0xFFD52B1E;
            case 'b' -> 0xFF1F4AA8;
            case 'y' -> 0xFFFFCE00;
            case 'g' -> 0xFF009246;
            case 'k' -> 0xFF111111;
            default -> 0xFFF2F2F2;
        };
    }

    /**
     * 仕切りは飾りなので掴ませない。クリック（左・右・中・シフト）はここで捨てる。サーバーへは何も届かず、
     * クリエイティブ画面が手に持たせることもない。
     */
    @SubscribeEvent
    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (overDivider(event.getScreen())) {
            event.setCanceled(true);
        }
    }

    /** 数字キーでホットバーへ入れ替える・Q で捨てる・ブロック選択キーで複製するのも同じく捨てる。 */
    @SubscribeEvent
    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!overDivider(event.getScreen())) {
            return;
        }

        Options options = Minecraft.getInstance().options;
        int key = event.getKeyCode();
        int scan = event.getScanCode();
        boolean grabs = options.keyDrop.matches(key, scan) || options.keyPickItem.matches(key, scan)
                || options.keySwapOffhand.matches(key, scan);

        for (KeyMapping hotbar : options.keyHotbarSlots) {
            grabs |= hotbar.matches(key, scan);
        }

        if (grabs) {
            event.setCanceled(true);
        }
    }

    /** 仕切りにカーソルを乗せてもツールチップを出さない。題は帯が既に見せている。 */
    @SubscribeEvent
    public static void onTooltip(RenderTooltipEvent.Pre event) {
        if (event.getItemStack().is(ModItems.TAB_DIVIDER.get())) {
            event.setCanceled(true);
        }
    }

    private static boolean overDivider(Screen screen) {
        if (!(screen instanceof CreativeModeInventoryScreen creative)) {
            return false;
        }

        Slot slot = creative.getSlotUnderMouse();

        return slot != null && slot.getItem().is(ModItems.TAB_DIVIDER.get());
    }

    /**
     * その行に載っている見出しの題。9枠が揃って同じ題の仕切りでなければ見出しではない。
     *
     * <p>題を持たない仕切り——見出しの手前で行末を埋めるための枠——もここで弾かれる。埋め草の行は
     * 存在しない（埋めるのは常に行の途中から末尾まで）が、埋め草だけが並ぶ行があっても帯は出ない。
     */
    @Nullable
    private static Component heading(AbstractContainerMenu menu, int row) {
        Component title = null;

        for (int column = 0; column < ModCreativeTabs.COLUMNS; column++) {
            ItemStack stack = menu.getSlot(row * ModCreativeTabs.COLUMNS + column).getItem();

            if (!stack.is(ModItems.TAB_DIVIDER.get())) {
                return null;
            }

            Component name = stack.get(DataComponents.CUSTOM_NAME);

            if (name == null || (title != null && !title.equals(name))) {
                return null;
            }

            title = name;
        }

        return title;
    }

    /** 行頭のスロットから横一列ぶんの帯を敷き、題を中央に、余った幅を罫で埋める。 */
    private static void draw(GuiGraphics graphics, Font font, Slot first, Component title) {
        // スロットの絵は枠の1px 外側まであるので、帯もその外まで届かせる。
        int left = first.x - 1;
        int right = first.x + ModCreativeTabs.COLUMNS * PITCH - 1;
        int top = first.y - 1;
        int bottom = first.y + 17;

        graphics.fill(left, top, right, bottom, BAR);
        graphics.fill(left, top, right, top + 1, TOP_EDGE);
        graphics.fill(left, bottom - 1, right, bottom, BOTTOM_EDGE);

        int width = font.width(title);
        int centre = (left + right) / 2;
        int textLeft = centre - width / 2;
        int rule = (top + bottom) / 2;

        graphics.fill(left + GAP, rule, textLeft - GAP, rule + 1, RULE);
        graphics.fill(textLeft + width + GAP, rule, right - GAP, rule + 1, RULE);

        graphics.drawString(font, title, textLeft, bottom - 13, TEXT, false);
    }

    private CreativeTabHeadings() {
    }
}
