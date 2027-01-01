# AshVehicles

Minecraft 1.21.1 / NeoForge 21.1.250 の車両・航空機 MOD。Java 21、GeckoLib 4.9.2、JEI・Distant Horizons 対応。`mod_id = ashvehicles`、`com.ashvehicles`。

## ビルドと実行

```
gradlew build        # ビルド（build/libs/ に両ローダー用の結合 jar）
gradlew runClient    # クライアント起動
gradlew runServer    # サーバ起動
gradlew runData      # データ生成（定義の検証はこれで通す）
```

- **ゲーム起動中に Gradle は走らない**（neoforge の jar をクライアントが掴む）。詳細は記憶ノート `gradle-blocked-while-game-runs`
- `runData` は新しい機体・兵器を足したときの一次検証。通らないものはコミットしない
- 戦闘 AI の判断ロジックは `python tool/ai/check/run_checks.py` で確かめる（javac を直に使うのでゲーム起動中も走る。確かめるのは判断の算術までで、試合の中の挙動ではない）

## 構造

Gradle は4フォルダ。**`neoforge26/`** は 26.1 版（主要機能は移植して 26.1.2 の実機で確認。遠景ゴーストは簡易版の `client/FarEntities`、体積の煙・手元の霧・貨物室チェストの描画・Sable は無し、JEI はコンパイルのみ。パッケージは `com.ashvehicles26`。Forge と同じく `neoforge26/rewrites.txt` を当て、`ported.txt`（`python tool/port.py neoforge26`）のファイルだけをビルドする。`common/` も一覧で絞る）。NeoForge の `@Mod` は `neoforge/…/loader/` の2つだけで、版を見て振り分ける。**`common/`** は 1.20.1 と 1.21.1 の両方でコンパイルが通るコードと全アセット・定義、**`neoforge/`** は 1.21.1 版の本体、**`forge/`** は 1.20.1 版（描画・サーバ起動・キー操作と射撃まで確認、マウス・GUI・音は未確認。Forge に適用するミキシンは `ashvehicles_forge.mixins.json`）。Forge は NeoForge 版のソースを正として `forge/rewrites.txt` の置換を当て、通るファイル（`forge/ported.txt`、`python tool/port.py` が書く）だけをビルドする。同じパスの丸ごと差し替えは `forge/overrides`、1.20.1 専用の互換クラスは `forge/src`（置換を当てない）。置換はファイル全体に当たる（複数行の規則可）。common は各ローダーが自分でコンパイルし、Forge 側は `com.ashvehicles_forge` へ移してから結合する。common に置けるのは `gradlew build` が両方で通るものだけ。下の表の `src/main/java/com/ashvehicles/` 配下は `common/` か `neoforge/` のどちらかにある。

| 場所 | 中身 |
|---|---|
| `{common,neoforge}/src/main/java/com/ashvehicles/` | `AshVehicles` / `AshVehiclesClient` / `Config` が入口 |
| `client/` (189) | 描画・HUD・カメラ・音。`ghost` `model`（`model/obj` が OBJ を GeckoLib の模型に焼く。`obj-models-bake-into-the-geckolib-cache`） `renderer` `screen` `particle` `sound` `item` |
| `entity/` (43) | `VehicleEntityBase` → `AircraftEntity` / `GroundVehicleEntity`、投射体、チャンク読み込み系 |
| `weapon/` (20) `sensor/` (4) | 兵装定義とシーカー |
| `match/` (9) `command/` (2) | チームデスマッチの帳簿と進行、AI の名簿と補充、`/tdm`（`/tdm ai` を含む） |
| `ai/` (89) | 地上車両と航空機の戦闘 AI（航空機は `AirPilot` と `ai/air`、`aircraft-bots-strike-from-passes`）。車両に付く操縦役（`bots-are-a-pilot-object-on-the-vehicle`）を、観測・地図・拠点・判断・戦術・経路・射撃・操縦・記録・版の層に分けてある（`battle-ai-is-layered-with-a-discrete-action-policy`、仕様書 `85 戦闘AI`）。試合を重ねて覚える地図はワールドに保存する（`map-memory-is-counted-not-trained`） |
| `mixin/` (29) | `ashvehicles.mixins.json`。チャンク送信・生成・描画順に手を入れている |
| `network/` (21) `registry/` (8) `data/` (6) | パケット、登録、定義読み込みとコンテンツパック |
| `tool/autoshot/` | 実機確認(mc-autoshot スキル)の台本。スキルが言う `tools/autoshot/` はこのプロジェクトではここ |
| `tool/vehicle-editor.html` | 機体定義のブラウザエディタ。当たり判定箱・パイロン・座席と目・カメラ・MFD（`camera.displays`、模型から自動検出）・履帯（`model.track`、専用タブ。ゲームと同じ敷き方で描き、帯だけが見る車輪の位置と半径の直し `axles` も置く）を1画面で置き、一人称／三人称の透視プレビューを持つ（`vehicle-editor-drives-headless`） |
| `docs/texture-guide.md` | テクスチャの書き方の手引き（他の AI にも渡せる自己完結版）。ゲームが読む規則・画風・手順・合格基準。画風の癖を変えたらここと `textures-are-pixel-art-panels` の両方を直す |
| `tool/import/` | `F:/AIModel/BBModels` の模型の一括取り込み。`build.py`（脚アニメ・座席パーツからの乗員位置・定義・性能表・レシピ・名前）。`sizes.py` が頭の抜けない最小倍率を `sizes.json` に書き、`all.sh` が build → 当たり判定箱 → パイロン → 座席 → 脚（`gearhide.py` が格納し終わった脚と扉を非表示にする。引数なしで全機）→ MFD を順に通す。模型を変えたら `sizes.py` の後に `all.sh` |
| `tool/dump_definitions.py` | 定義ファイルから実装一覧（機体・兵装の数値表）を Obsidian の `データ/` に生成 |
| `tool/geo_to_bbmodel.py` | 書き出し済みの geo.json・png・animation.json を `bbmodel/<種類>/<id>.bbmodel` 1つにまとめる（ゲームが読むのと逆向き） |
| `tool/make_weapon_icon.py` | 兵装の geo から 16×16 のアイテムアイコンを起こす。手描きの下地 |
| `tool/pylons/` | 航空機の外部ステーションを当たり判定箱から置き直す。実機の配置は `layouts.py`（機体ごとの並びと翼幅方向の位置）、高さ・翼弦方向・翼端レールは `apply_layouts.py` が箱の面から測る。確かめは `audit.py`（`pylons-sit-on-the-hitbox-skin`） |
| `tool/gear/` | 航空機の降着装置。`ground.py` が脚を下ろした車輪の最下点を −0.01 に揃え（脚ごと平行移動か脚柱を伸ばす）、`solve.py` が格納した脚が当たり判定箱の中に隠れる角を解き（今の軸と向きは保つ）、`apply.py` が `gear_up`/`gear_down` の両方へ書く。扉は `doors.py`、監査は `audit.py`、絵は `views.py`/`legview.py`。順番は接地が先（`gear-stows-inside-the-hitbox`）。尾輪式の機首上げは定義に書かず、ゲームが読み込み時に模型の車輪から出す（`aircraft/Stance`） |
| `tool/seats/` | 航空機の座席（`airframe.seats`）と一人称の目（`camera.cockpit`・座席の `eye`）を模型の座面・背もたれ・天蓋・グレアシールドから置き直す。実機の乗員配置は `crew.py`、測って書くのは `place.py`（目が先、体は頭が天蓋に収まるまで沈める）。確かめは `audit.py` と断面図の `views.py`。目を動かしたら `tool/mfd/place.py --apply` → `place.py --displays-only`（`seats-and-eyes-are-placed-from-the-model`） |
| `tool/cockpit/` | 内装の貧弱な航空機に C-130 の操縦室を組む。`kit.py` が部品（座席・計器盤・画面・操縦桿/操縦輪・ペデスタル・コンソール・床・壁）を新しいボーン `flightdeck` として bbmodel に足し、目から見える面だけ空きテクセルへ 4 画素/単位で詰めて C-130（Tu-95 は緑青）の配色で塗る。寸法は機体ごとに `specs.py`（`--from-head` で HEAD の模型から組む）。組んだら `tool/seats/place.py --apply`（`cockpit-kit-is-the-c130-flight-deck`） |
| `tool/mfd/` | 画面を書いていない航空機の MFD を `camera.displays` に置く。模型の画面キューブ、無ければ汎用の3枚を当たり判定箱の計器盤の面へ（`place.py`）。盤の無い客席には `generic_cockpit: false`。ボタンは模型の四角、無ければ縁の内側のソフトキー。座席や目を動かしたら再実行。確かめは模型のキューブに対して `model_audit.py`（見える形はこちらが正）、箱に対して `audit.py`（`mfds-sit-on-the-hitbox-panel`） |
| `tool/livery/` | 航空機の別塗装 3 種（`dark` 暗灰の単色・`splinter` 青の迷彩・`ace` 暗灰に翼端と尾翼の先の橙）を、機体ごとの bbmodel の模型と絵から `textures/entity/<id>/<塗装>.png` へ書く `build.py`。外から見える画素だけ塗り替え（26 方向の深度で判定、内装・キャノピー越しの操縦室・脚収納は元のまま）、小さな標識・機首・暗部は残し、元の絵の 1 画素の線は輝度の高域として載せ直す。`--views` で `drafts/liveries/<id>.png` に元＋3 種の見比べ。手描きの png で上書きしてよい（`aircraft-liveries-are-hand-drawn-pngs`） |
| `tool/ranges/` | レーダーの探知距離・受信機を実機の公表値そのまま（1 ブロック = 1 m）、ミサイルのロック距離とシーカー距離を機体速度と同じ圧縮（1000×(km)^0.35 ブロック）で書く `apply.py`。ミサイルはその距離でちょうど力尽きるよう、`RocketEntity.steer` と同じ規則の模擬で motor と drag を解く。`--apply` で書き、後は `dump_definitions.py` と `trainer/build_data.py`（`ranges-are-compressed-like-speeds`） |
| `dev/tool/tree/` | 作業台の技術ツリー(国×役割×時代)。`build.py` の表から車両レシピの `"tree"` を書く。同じ鎖の1つ前を作る(レシピ帳に残る)と解放、クリエイティブは制限なし。機体を足したら表に1語足して実行(`tool/import/build.py` はレシピを書き直すので後にもう一度) |
| `dev/tool/otomatic/` | OTOMATIC。持ち込みの `F:/AIModel/BBModels/otomatic_green.bbmodel` から、追尾レーダーの首だけ俯仰するよう台座を分けて bbmodel を書き、定義の寸法を合わせる `build.py`。後に `node dev/tool/import/boxes.js otomatic:vehicle` |
| `dev/tool/tanks/` | 大戦戦車8両とメルカバ。`build.py` が jgsdf の書き出しを流用して定義・レシピ・名前と大戦戦車砲7門を書く（弾は共用の戦車砲弾、弾道は砲の `rounds` で上書き）。後に `boxes.js`・`tree/build.py`・`reload/build.py --missing` |
| `dev/tool/jgsdf/` | 16式・90式・10式・M1A2・87式自走高射機関砲・ゲパルトと 105mm 砲・35mm 連装砲。持ち込みの模型（`F:/AIModel/BBModels`）から定義とレシピを書く `build.py`。後に `node dev/tool/import/boxes.js <id>:vehicle` と `dev/tool/tree/build.py` |
| `dev/tool/heavy/` | FV721 フォックス・マウス・ヤークトティーガー・BMPT と 128mm PaK 44・2A42・RARDEN・AGS-17。`build.py` が jgsdf/tanks の書き出しで定義・レシピ・名前を書く(BMPT はアタカ4発と擲弾銃2座を足す)。後に `boxes.js <id>:vehicle`、`tree/build.py`、`reload/build.py --missing` |
| `dev/tool/italy/` | フレッチャ・OF-40・アリエテ・チェンタウロ。`build.py` が jgsdf の書き出しを流用して持ち込みの模型から定義・レシピ・名前を書く。後に `boxes.js <id>:vehicle` と `tree/build.py` |
| `dev/tool/wave4/` | ADATS・A7V・8.8cm Flak 36・BMP-1TS。`build.py` が jgsdf/tanks/heavy の書き出しで持ち込みの模型から定義・兵装3つ(57mm ノルデンフェルト・2A72・ADATS ミサイル)・レシピ・名前を書く(A7V は全砲が砲座、Flak は車外操作の砲架)。後に `boxes.js adats:vehicle a7v:vehicle flak_88:vehicle bmp_1ts:vehicle` と `tree/build.py` |
| `dev/tool/ddg125/` | イージス艦 DDG-125。持ち込みの `F:/AIModel/BBModels/ddg125_usn.bbmodel`（実寸なので scale 1）と定義・レシピを `build.py` が書く（数値はズムウォルト流用）。後に `MIN_CUBE=12 node dev/tool/import/boxes.js ddg125:vehicle`（付けないと手すりまで箱になり 1800 個超） |
| `dev/tool/cvn73/` | 空母 CVN-73。持ち込みの `F:/AIModel/BBModels/cvn73_usn.bbmodel`(実寸、scale 1)と定義・レシピ・名前を `build.py` が書く(DDG-125 を流用、CIWS 2基と M2 4挺、発射機1つ)。後に `MIN_CUBE=24 node dev/tool/import/boxes.js cvn73:vehicle`、最後に `dev/tool/cvn73/deck.py`(ブラスト・ディフレクターとシャトルのボーン、エレベーターの箱の mount。座標の検算は `--check`) |
| `dev/tool/yamato/` | 戦艦大和。持ち込みの `F:/AIModel/BBModels/yamato_1945.bbmodel`(実寸、scale 1)から、砲身を砲塔ごとに束ねて対空砲身を水平にした写しと定義・兵装4つ・レシピ・名前を `build.py` が書く(CVN-73 を流用)。後に `MIN_CUBE=12 node dev/tool/import/boxes.js yamato:vehicle` と `dev/tool/tree/build.py` |
| `dev/tool/missouri/` | 戦艦ミズーリ。持ち込みの `F:/AIModel/BBModels/missouri_1945.bbmodel`(実寸)から、主砲身を砲塔ごとに束ね、対空砲を水平にした写しと定義・兵装3つ(40mm は `bofors_40` を流用)・レシピ・名前を `build.py` が書く。後に `MIN_CUBE=12 node dev/tool/import/boxes.js missouri:vehicle` と `dev/tool/tree/build.py` |
| `dev/tool/nelson/` | 戦艦ネルソン。持ち込みの `F:/AIModel/BBModels/nelson_1931.bbmodel`(実寸)から定義・兵装4つ・レシピ・名前を `build.py` が書く(ミズーリと同じ形)。後に `MIN_CUBE=12 node dev/tool/import/boxes.js nelson:vehicle`、`dev/tool/tree/build.py`、`dev/tool/reload/build.py --missing` |
| `dev/tool/lcu/` | 揚陸艇 LCU Mk10・LCU 1610。持ち込みの `F:/AIModel/BBModels/lcu_mk10_rm.bbmodel`・`lcu1610_usn.bbmodel`(実寸)の艦首道板の蝶番を甲板前縁へ移した写しと定義・レシピ・名前を `build.py` が書き、箱(道板の `mount: ramp` 込み)も作る。後に `dev/tool/tree/build.py`。車両の道板は H キー、`ramp_travel` が負なら艦首側へ倒れる |
| `tool/kamaz/` | KAMAZ-5350。持ち込みのシャシー（`F:\Model\KAMAZ 5350 V.bbmodel`）に平荷台のボーン `bed` を足し、模型と `vehicle/kamaz_5350.json` を `build.py` が書く。荷台（`hull.bed`）に砲架のアイテムで右クリックして積む（`truck-bed-carries-emplacements`） |
| `tool/afterburner/` | アフターバーナーのノズル位置（`engine.afterburner.nozzles`）。x・高さは `views.py`（後ろと横の絵を `drafts/afterburner/` に）で読んで `apply.py` の表に書き、前後は模型の最後端を測って定義へ書く。模型を変えたら打ち直す |
| `tool/reload/` | 主砲の装填音。`source.ogg`（持ち込みの録音）から、装填のある主砲ごとに音程を保ったまま装填時間ちょうどへ伸ばした mono の `sounds/reload_<砲>.ogg` と `sounds.json` の `weapon.<砲>.reload` を `build.py` が書く。主砲の `rounds_per_second` を変えたら打ち直す（`ReloadSounds` は撃った tick に鳴らし、鳴り終わりが装填完了） |
| `tool/perf/` | 飛行の JFR（`run/ash.jfr`）から、CPU をどのスレッドの組が使い、地形生成のどの段が食っているかを読む `WorldgenProfile.java`（`java tool/perf/WorldgenProfile.java <jfr> [開始秒 終了秒]`、ゲーム起動中も走る。`c2me-rewrites-the-chunk-rules`）と、`BoneMesh` が GeckoLib と同じ頂点を書くかを全模型で照合して書き込み時間を比べる `ModelDraw.java`（`dev/tool/perf/`） |
| `tool/ai/` | 戦闘 AI の学習の段取りをゲームの外で回す Python（版の比較 `evaluate.py`・次の候補 `propose_version.py`・学習用 CSV `export_dataset.py`・覚えた地図の画像 `map_memory.py`）、覚えた地図と戦闘をワールドの地形に重ねて見るブラウザのビューア `viewer/index.html`、判断ロジックの合成試験 `check/`、判断の層と AI の航空機を JS に写した代理の試合（会場は自動生成か Minecraft のワールド）を Worker で並列に回して版のパラメータを進化させるブラウザの学習器 `trainer/`（`browser-trainer-evolves-versions-in-a-proxy-sim`。ゲームの式を変えたら `trainer/sim/` も直し `trainer/build_data.py` を打ち直す） |

**コンテンツは定義ファイル駆動**。`common/src/main/resources/data/ashvehicles/ashvehicles/` に（名前空間の直下に置かないのは他 MOD との衝突のため。`definition-folders-are-namespaced-by-mod`） aircraft 78 / vehicle 64 / weapon 125 / ammunition 12 / rack 3 / equipment 1。**登録の本体は Java ではなく定義ファイル**なので、新規追加はまずここを見る（`what-a-new-machine-needs` / `what-a-new-weapon-needs`）。模型は **`assets/…/bbmodel/<種類>/<id>.bbmodel`**（同梱の 103 模型はすべてこれ。テクスチャとアニメーションも兼ね、geo.json・png・animation.json は 2026-11-03 に削除した）。他に `assets/…/geo/entity/<id>.geo.json` か `assets/…/obj/entity/<id>.obj`（Blockbench の画面の向きのまま、`o` がボーン名。蝶番と親子は横の `<id>.bones.json`）、または `assets/…/bbmodel/entity/<id>.bbmodel` 1つ（テクスチャとアニメーションも兼ねる。`bbmodel-files-stand-in-for-geo-texture-and-animation`）。

## 記憶と記録（重要）

このプロジェクトの設計判断・ハマりどころは **記憶ノート**に蓄積してある。セッション開始時に索引 `MEMORY.md` が読み込まれる。

- 実体: `C:\Users\nagis\.claude\projects\F--Java-AshVehicles\memory\`
- 同じものが Obsidian から見える: `G:\Obsidian\AshVehicle Vault\memory\`（ジャンクション、双方向）

**運用ルールは記憶ノート側に置いてある**。以下は毎回そこを正とすること:

| 判断 | 読むノート |
|---|---|
| 何かを記憶に残すべきか | `what-to-remember-and-what-to-drop` |
| いつ勝手に記憶を書いてよいか | `when-to-write-memory-unprompted` |
| コードを変えたとき何を記録するか | `what-to-record-when-code-changes` |
| 設計判断を残すときの書式 | `adr-format-for-decisions` |

人間向けの案内（分野別マップ・検索の仕方・テンプレート）はヴォルト直下の `00 使い方` `01 分野別マップ` `24 Obsidian 検索ルール`。

**仕様書はヴォルトの `仕様書/` にある**（`G:\Obsidian\AshVehicle Vault\仕様書\`、入口は `00 索引`）。記憶ノートとは役割が違う:

| 知りたいこと | 見る場所 |
|---|---|
| 何がどこにあるか・どう作られているか | `仕様書/`（`10 全体構成` `20 機体と車両` `30 兵装と投射体` `40 センサー・照準・計器` `50 ワールド読み込みと描画` `60 ネットワークと同期` `70 定義ファイル仕様` `80 チームデスマッチ` `85 戦闘AI`） |
| 実装済みの数値 | `仕様書/データ/`（`python tool/dump_definitions.py` で再生成。手で編集しない） |
| NeoForge のどこへ手を掛けているか | `NeoForge/`（ビルド・登録・イベント・ミキシン・パック。入口は `00 NeoForge 一覧`） |
| なぜその形なのか・どこで転ぶか | `memory/` |

**構造を変えたら該当する仕様書ノートを直す。定義ファイルを足したらデータを再生成する。**

## 作業上の約束

- イベント登録は `com.ashvehicles.compat.EventBusSubscriber` を使う。NeoForge の注釈は使わない（26.1 と単一 jar にすると 26.1 が 1.21.1 のクラスを読む）
- 新規 Java ファイルや `'` を含む本文は **Write/Edit で書く**。Bash heredoc は壊れる（`bash-heredoc-breaks-on-apostrophes`）
- 記憶ノートを 1 件足したら **`MEMORY.md` と `01 分野別マップ` の両方**に行を足す
- 既存の記憶と矛盾する事実を見つけたら、新規に書くのではなく**該当ノートを直す**
