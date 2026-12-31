package com.ashvehicles.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.ashvehicles.client.model.VehicleGeoModel;
import com.ashvehicles.entity.AircraftEntity;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * 航空機の塗装（リバリー）。手描きの絵を置くだけで選べるようになる。
 *
 * <pre>
 * assets/&lt;名前空間&gt;/textures/entity/&lt;機体ID&gt;/&lt;塗装名&gt;.png
 * 例: assets/ashvehicles/textures/entity/su_30sm/dark.png
 * </pre>
 *
 * <p>絵は機体の標準のテクスチャ（bbmodel に埋め込まれた物）と<b>同じ大きさ・同じ UV の並び</b>で描く。模型は
 * そのままで、貼る絵だけが入れ替わる。標準の絵を書き出して塗り直すのが早い——操縦室の内装の画素は標準のまま
 * 残すこと（塗装は外装だけの物なので）。名前空間は機体の物（MOD 本体の機体なら {@code ashvehicles}、
 * コンテンツパックの機体ならそのパックの）で、リソースパックから足すこともできる。
 *
 * <p>塗装名は {@link AircraftEntity#isLiveryName} の通り小文字・数字・下線だけ。画面に出す名前は言語ファイルの
 * {@code livery.<名前空間>.<機体ID>.<塗装名>}、無ければ {@code livery.ashvehicles.<塗装名>}（機体を問わない
 * 共通の名前）、それも無ければファイル名そのまま。
 *
 * <p>どの塗装を選んだかは機体が持ち歩き同期する（{@link AircraftEntity#getLivery}）。その絵を持っていない
 * クライアント（リソースパックを入れていない人）には標準の絵で見える。
 */
public final class Liveries {
    private static final String DIRECTORY = "textures/entity";
    private static final String EXTENSION = ".png";

    /** 機体ID → 塗装名 → テクスチャ。名前順。リロードで丸ごと差し替える（読むのは描画スレッドと画面）。 */
    private static volatile Map<ResourceLocation, Map<String, ResourceLocation>> found = Map.of();

    private Liveries() {
    }

    /** リソースのリロードのたびに。{@code AshVehiclesClient.onRegisterReloadListeners} から。 */
    public static void reload(ResourceManager resources) {
        Map<ResourceLocation, Map<String, ResourceLocation>> next = new HashMap<>();

        resources.listResources(DIRECTORY, location -> location.getPath().endsWith(EXTENSION))
                .keySet()
                .forEach(location -> {
                    // textures/entity/<機体ID>/<塗装名>.png の形だけ。直下の <機体ID>.png は標準の絵。
                    String rest = location.getPath().substring(DIRECTORY.length() + 1);
                    int slash = rest.indexOf('/');

                    if (slash <= 0 || rest.indexOf('/', slash + 1) >= 0) {
                        return;
                    }

                    String name = rest.substring(slash + 1, rest.length() - EXTENSION.length());

                    if (!AircraftEntity.isLiveryName(name) || name.isEmpty()) {
                        return;
                    }

                    ResourceLocation aircraft = ResourceLocation.fromNamespaceAndPath(location.getNamespace(),
                            rest.substring(0, slash));
                    next.computeIfAbsent(aircraft, key -> new TreeMap<>()).put(name, location);
                });

        Map<ResourceLocation, Map<String, ResourceLocation>> frozen = new HashMap<>();
        next.forEach((aircraft, liveries) -> frozen.put(aircraft, Collections.unmodifiableMap(liveries)));
        found = Collections.unmodifiableMap(frozen);
    }

    /**
     * 描く絵。選ばれた塗装の絵が無ければ（標準、または持っていない塗装）標準の絵。描画のたびに呼ばれるので
     * 引くだけにしてある。
     */
    public static ResourceLocation texture(ResourceLocation aircraft, String livery) {
        if (!livery.isEmpty()) {
            Map<String, ResourceLocation> liveries = found.get(aircraft);

            if (liveries != null) {
                ResourceLocation texture = liveries.get(livery);

                if (texture != null) {
                    return texture;
                }
            }
        }

        return VehicleGeoModel.textureFile(aircraft);
    }

    /** この機体の塗装名。標準（空文字）を先頭に、残りは名前順。 */
    public static List<String> of(ResourceLocation aircraft) {
        List<String> names = new ArrayList<>();
        names.add(AircraftEntity.STANDARD_LIVERY);
        names.addAll(found.getOrDefault(aircraft, Map.of()).keySet());
        return names;
    }

    /** 画面に出す名前。 */
    public static Component name(ResourceLocation aircraft, String livery) {
        if (livery.isEmpty()) {
            return Component.translatable("livery.ashvehicles.standard");
        }

        String shared = "livery.ashvehicles." + livery;

        return Component.translatableWithFallback(
                "livery." + aircraft.getNamespace() + "." + aircraft.getPath() + "." + livery,
                net.minecraft.client.resources.language.I18n.exists(shared)
                        ? net.minecraft.client.resources.language.I18n.get(shared)
                        : livery);
    }
}
