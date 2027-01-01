package com.ashvehicles.client;

import java.util.Map;

import com.ashvehicles.data.Nations;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.IItemDecorator;

/** アイテムの右上に、国旗を対角線で切った三角を重ねる。 */
public final class NationFlags implements IItemDecorator {
    public static final NationFlags INSTANCE = new NationFlags();

    // 8x8 の国旗。描くのは右上の半分(y 行目は x >= y)だけなので、図柄はそちらに寄せてある。
    private static final Map<String, String[]> FLAGS = Map.ofEntries(
            flag("us", "bwbbrrrr", "bbwbwwww", "bwbbrrrr", "bbwbwwww",
                    "rrrrrrrr", "wwwwwwww", "rrrrrrrr", "wwwwwwww"),
            flag("ru", "wwwwwwww", "wwwwwwww", "bbbbbbbb", "bbbbbbbb",
                    "rrrrrrrr", "rrrrrrrr", "rrrrrrrr", "rrrrrrrr"),
            flag("ua", "bbbbbbbb", "bbbbbbbb", "bbbbbbbb", "bbbbbbbb",
                    "yyyyyyyy", "yyyyyyyy", "yyyyyyyy", "yyyyyyyy"),
            flag("cn", "rrrryrrr", "rrryyyry", "rrrryrrr", "rrryryry",
                    "rrrrrrrr", "rrrrrrrr", "rrrrrrrr", "rrrrrrrr"),
            flag("jp", "wwwwwwww", "wwwwrrww", "wwwrrrrw", "wwwwrrww",
                    "wwwwwwww", "wwwwwwww", "wwwwwwww", "wwwwwwww"),
            flag("de", "kkkkkkkk", "kkkkkkkk", "rrrrrrrr", "rrrrrrrr",
                    "yyyyyyyy", "yyyyyyyy", "yyyyyyyy", "yyyyyyyy"),
            flag("gb", "bbbwrwbb", "wwwwrwww", "rrrrrrrr", "wwwwrwww",
                    "bbbwrwbb", "bbbwrwbb", "bbbwrwbb", "bbbwrwbb"),
            flag("fr", "bbbwwrrr", "bbbwwrrr", "bbbwwrrr", "bbbwwrrr",
                    "bbbwwrrr", "bbbwwrrr", "bbbwwrrr", "bbbwwrrr"),
            flag("se", "bbbbybbb", "bbbbybbb", "yyyyyyyy", "bbbbybbb",
                    "bbbbybbb", "bbbbybbb", "bbbbybbb", "bbbbybbb"),
            flag("it", "gggwwrrr", "gggwwrrr", "gggwwrrr", "gggwwrrr",
                    "gggwwrrr", "gggwwrrr", "gggwwrrr", "gggwwrrr"),
            flag("il", "wwwwwwww", "bbbbbbbb", "wwwwbwww", "wwwbwbww",
                    "wwwwbwww", "wwwwwwww", "bbbbbbbb", "wwwwwwww"));

    private static Map.Entry<String, String[]> flag(String nation, String... rows) {
        return Map.entry(nation, rows);
    }

    @Override
    public boolean render(GuiGraphics graphics, Font font, ItemStack stack, int x, int y) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        String nation = Nations.of(id);

        if (nation == null || !FLAGS.containsKey(nation)) {
            return false;
        }

        String[] rows = FLAGS.get(nation);

        graphics.pose().pushPose();
        // 立体のアイテムより手前へ。
        graphics.pose().translate(0, 0, 200);

        for (int row = 0; row < 8; row++) {
            // 斜めの縁を暗くして、明るいアイテムの上でも三角に見せる。
            graphics.fill(x + 7 + row, y + row, x + 8 + row, y + row + 1, 0xFF202020);

            for (int column = row; column < 8; column++) {
                graphics.fill(x + 8 + column, y + row, x + 9 + column, y + row + 1,
                        CreativeTabHeadings.colour(rows[row].charAt(column)));
            }
        }

        graphics.pose().popPose();

        return false;
    }
}
