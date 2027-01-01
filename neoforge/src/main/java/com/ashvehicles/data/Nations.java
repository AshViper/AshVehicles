package com.ashvehicles.data;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.minecraft.resources.ResourceLocation;

/**
 * 機体・車両・兵装の国。国旗の印とクリエイティブタブの並びが読む。機体と兵装は定義ファイルの
 * {@code nation}、車両の定義にはその欄が無い（コーデックが16項目で満杯）のでここの表。
 */
public final class Nations {
    /** クリエイティブタブに並ぶ順。{@code de-ww2} のような時代の枝は国にまとめる。 */
    public static final List<String> ORDER = List.of("us", "ru", "ua", "cn", "jp", "de", "gb", "fr", "se", "it", "il");

    private static final Map<String, String> VEHICLES = Map.ofEntries(
            Map.entry("2s1_gvozdika", "ru"), Map.entry("bm_21", "ru"), Map.entry("bmd_4", "ru"),
            Map.entry("bmpt", "ru"), Map.entry("btr_80", "ru"), Map.entry("ciws_phalanx", "us"),
            Map.entry("cv_90", "se"), Map.entry("d_30", "ru"), Map.entry("grim_2", "ru"),
            Map.entry("kamaz_5350", "ru"), Map.entry("kf41", "it"), Map.entry("leopard_2a4", "de"), Map.entry("leopard_2a6", "de"),
            Map.entry("m3a3_bradley", "us"), Map.entry("m_777", "us"), Map.entry("mt_lb", "ru"),
            Map.entry("otomatic", "it"), Map.entry("freccia", "it"), Map.entry("of40", "it"),
            Map.entry("ariete", "it"), Map.entry("centauro", "it"),
            Map.entry("p_1000", "de"), Map.entry("fv721", "gb"), Map.entry("maus", "de"), Map.entry("jagdtiger", "de"), Map.entry("a7v", "de"), Map.entry("flak_88", "de"), Map.entry("adats", "us"), Map.entry("bmp_1ts", "ua"), Map.entry("pantsir_s1", "ru"),
            Map.entry("pzh_2000", "de"), Map.entry("t_64bv", "ru"), Map.entry("t_80bv", "ru"),
            Map.entry("t_80u", "ru"), Map.entry("t_90m", "ru"), Map.entry("tos", "ru"), Map.entry("type81", "jp"), Map.entry("type10", "jp"),
            Map.entry("type16", "jp"), Map.entry("type90", "jp"),
            Map.entry("type87", "jp"), Map.entry("m1a2", "us"), Map.entry("gepard", "de"),
            Map.entry("zu_23", "ru"), Map.entry("ddg125", "us"), Map.entry("cvn73", "us"), Map.entry("yamato", "jp"), Map.entry("nelson", "gb"), Map.entry("missouri", "us"), Map.entry("lcu1610", "us"), Map.entry("lcu_mk10", "gb"),
            Map.entry("tiger_1", "de"), Map.entry("panther", "de"), Map.entry("m4_sherman", "us"),
            Map.entry("t_34_85", "ru"), Map.entry("kv_1", "ru"), Map.entry("kv_2", "ru"), Map.entry("is_2", "ru"), Map.entry("strv_103", "se"), Map.entry("leclerc", "fr"), Map.entry("challenger_2", "gb"),
            Map.entry("chi_ha", "jp"), Map.entry("churchill", "gb"), Map.entry("merkava", "il"));

    /** 国のコード。国を持たない物は {@code null}。 */
    public static String of(ResourceLocation id) {
        Optional<String> nation;

        if (Definitions.AIRCRAFT.has(id)) {
            nation = Definitions.AIRCRAFT.get(id).airframe().nation();
        } else if (Definitions.VEHICLES.has(id)) {
            nation = Optional.ofNullable(id.getNamespace().equals("ashvehicles") ? VEHICLES.get(id.getPath()) : null);
        } else {
            nation = Definitions.weapon(id).nation();
        }

        return nation.map(code -> code.split("-")[0]).orElse(null);
    }

    /** 並べ替えの鍵。知らない国と国の無い物は最後。 */
    public static int order(ResourceLocation id) {
        String nation = of(id);
        int index = nation == null ? -1 : ORDER.indexOf(nation);
        return index < 0 ? ORDER.size() : index;
    }

    private Nations() {
    }
}
