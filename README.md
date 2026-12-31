# AshVehicles

Minecraft の車両・航空機 MOD です。1 つの jar が **Forge 1.20.1**、**NeoForge 1.21.1**、**NeoForge 26.1** に対応します。現在のバージョンは 1.0.5 です。

- 航空機 78 機、車両 50 両、兵装 111 種、弾種 12 種（定義ファイルの数）
- 艦は開発中。クリエイティブタブに出るのは DDG-125・空母 CVN-73・戦艦大和。DDG-125 は艦橋、VLS と SM-2、CIWS と機関砲の砲手席、舵と傾き、白波、航海灯を備える
- レーダー、MFD/HUD、技術ツリー付きの作業台
- チームデスマッチ（`/tdm`）と戦闘 AI（`/tdm ai`）
- 機体や兵装は定義ファイル（JSON）で追加でき、コンテンツパックにも対応

## 遊ぶ（jar を入れて起動する）

| | Forge 版 | NeoForge 版 | NeoForge 26.1 版 |
|---|---|---|---|
| Minecraft | 1.20.1 | 1.21.1 | 26.1.2 |
| ローダー | Forge 47 以上 | NeoForge 21.1.250 以上 | NeoForge 26.1.2.130 以上 |
| Java | 17 | 21 | 25 |
| 必須 MOD | GeckoLib (Forge) 4.4.6 以上 | GeckoLib (NeoForge) 4.9.2 以上 | GeckoLib (NeoForge) 5.5.3 以上 |

JEI と Distant Horizons は任意です。

1. 対象のローダーをインストールする。
2. `ashvehicles-1.0.5.jar` と、そのローダー用の GeckoLib を `mods/` に入れる。
3. ゲームを起動する。サーバーで遊ぶ場合は、サーバーとクライアントの両方に同じものを入れる。

> Forge 1.20.1 版は移植中です。描画・キー操作・射撃は開発環境で確認済みですが、マウス操作・GUI・音・ミサイル/爆弾・マルチプレイは未確認です。
>
> NeoForge 26.1 版は主要機能のみの移植です。遠景の機体は簡易表示で、体積の煙などはありません。

## 開発環境で起動する

JDK 21 が必要です（Forge 版用の Java 17 は Gradle が自動で取得します）。
`gradle.properties` で Gradle に最大 20 GB（`-Xmx20G`）を割り当てています。メモリが少ない PC では下げてください。

リポジトリのルートで実行します。Windows の PowerShell では `gradlew` を `.\gradlew` に置き換えてください。

| 起動するもの | コマンド |
|---|---|
| クライアント（NeoForge 1.21.1） | `gradlew runClient` |
| 2 つ目のクライアント | `gradlew runClient2` |
| サーバー（NeoForge 1.21.1） | `gradlew runServer` |
| クライアント（Forge 1.20.1） | `gradlew :forge:runAutoshot` |
| データ生成（定義ファイルの検証） | `gradlew runData` |

- `runClient` は `-PquickPlayWorld=<ワールド名>` でワールドに、`-PquickPlayServer=localhost` でサーバーに直接入れます。
- Forge 版のゲームフォルダは `forge/run/autoshot` です。ここに `autoshot.txt` があると、台本を実行して自動で終了します。
- ゲームの起動中は、jar がロックされるためビルドできません。

## jar をビルドする

```
gradlew build
```

`build/libs/ashvehicles-1.0.5.jar` が全版対応の jar です。

IntelliJ IDEA では、プロジェクトを開いて Gradle を読み込み、実行構成で Gradle タスク `merged` を実行しても作れます。

## 主な操作（初期設定）

キー割り当ては設定画面で変更できます（Forge 版も同じ初期値です）。

| 航空機 | キー |
|---|---|
| ピッチ | W（機首下げ） / S（機首上げ） |
| ロール / ヨー | A・D / Q・E |
| スロットル | 左 Shift / 左 Ctrl |
| 脚 / フラップ / エアブレーキ | G / F / B |
| 爆弾倉 / 後部ハッチ / VTOL | O / H / R |
| マウス照準 / ホバー | M / Space |
| フレア・チャフ放出 / 切替 | C / V |
| レーダーロック / モード | L / I |
| 兵装投棄 | J |

| 車両・共通 | キー |
|---|---|
| 前進・後退・操舵 / ブレーキ | W・S・A・D / Space |
| 照準 / 同軸機銃 | 右クリック / Z |
| 降車 / 座席切替 | 左 Alt / K |
| 消火・修理 / スポット | U / X |

## ディレクトリ

| 場所 | 中身 |
|---|---|
| `common/` | 両ローダー共通のコード、アセット、定義ファイル |
| `neoforge/` | NeoForge 1.21.1 版の本体 |
| `forge/` | Forge 1.20.1 版（NeoForge のソースを `forge/rewrites.txt` で置換してビルド） |
| `neoforge26/` | NeoForge 26.1 版 |
| `dev/tool/` | 機体エディタ、定義・模型の生成スクリプト |
| `docs/` | [テクスチャの書き方](docs/texture-guide.md) |

## ライセンス

All Rights Reserved。`TEMPLATE_LICENSE.txt` は、元にした NeoForge MDK のテンプレートに対するライセンスです。
