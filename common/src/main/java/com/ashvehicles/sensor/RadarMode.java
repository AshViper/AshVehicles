package com.ashvehicles.sensor;

/**
 * レーダーが今何をしているか。乗員が {@code radar_mode} のキーで OFF → RWS → TWS と回し、STT はロックの
 * キーで入る（{@link Sensors#mode}）。
 *
 * <p>実機の空対空レーダーの3つの基本の使い方そのもの。違いは「何を知るか」と「相手に何を知らせるか」の
 * 交換で、どれも片方を買えばもう片方を払う。
 */
public enum RadarMode {
    /**
     * 電波を出さない。何も見えず、誰の受信機にも聞こえない。ステルス機と待ち伏せの道具で、自分の受信機と
     * 熱源追尾だけで戦う。
     */
    OFF,
    /**
     * 捜索中測距（Range While Search）。走査範囲を全部掃き、見つけた物を見つけた位置に点で置く。点は動かず、
     * 次に掃くまで古くなっていく。相手の受信機には「捜索」として聞こえる。
     */
    RWS,
    /**
     * 走査中追尾（Track While Scan）。範囲を方位 ±30 度に絞って速く掃き、見つけた物を航跡にして速度まで
     * 読む。航跡に向けてロックしても相手には「捜索」のまま聞こえ、アクティブ弾はデータリンクで航跡を
     * 受け取る——撃たれたことを相手が知るのはミサイルがシーカーを点けた時になる。
     */
    TWS,
    /**
     * 単一目標追尾（Single Target Track）。ビームを1つの相手に向けたまま離さない。毎 tick 照らすので
     * 保持は確かになり、セミアクティブ弾はこれが無いと飛べない。その代わり他は何も見えず、相手の受信機は
     * 「ロック」を鳴らす。ロックのキーで入る状態で、{@code radar_mode} の輪には無い。
     */
    STT;

    private static final RadarMode[] BY_ID = values();

    public static RadarMode byId(int id) {
        return BY_ID[Math.floorMod(id, BY_ID.length)];
    }

    /** 電波を出しているか。 */
    public boolean radiating() {
        return this != OFF;
    }

    /** スコープの左上に出す3文字。 */
    public String label() {
        return this == OFF ? "OFF" : this.name();
    }

    /** {@code radar_mode} のキーで次に回る先。STT からは捜索へ戻る。 */
    public RadarMode next() {
        return switch (this) {
            case OFF -> RWS;
            case RWS -> TWS;
            case TWS, STT -> OFF;
        };
    }
}
