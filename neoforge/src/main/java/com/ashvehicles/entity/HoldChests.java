package com.ashvehicles.entity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.annotation.Nullable;

import org.joml.Quaternionf;

import com.ashvehicles.aircraft.AircraftDefinition;
import com.ashvehicles.item.WrenchItem;
import com.ashvehicles.vehicle.Attitude;
import com.ashvehicles.vehicle.GroundVehicleDefinition;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * 貨物室の床に置いたチェスト。機体が持つデータであり、エンティティではない。
 *
 * <p>搭乗者にしないのは、機体の搭乗者は「機体（貨物）か、それ以外（乗員）か」で数えられているからだ。座席の割り当て、
 * 定員、解体の可否、残骸の降ろし方がその2択を見ているので、3つ目の種類を混ぜると全部に例外が要る。機体の座標に
 * 固定された置物なら、位置も保存も畳んだアイテムへの持ち越しも機体のものがそのまま効く。
 *
 * <p>場所は機体の軸で 1 ブロック刻み（中心が整数）。置ける広さは定義ファイルの {@code hold.deck} が持ち、載る高さは置くときに機体の箱で測る。
 * 中身はサーバーだけが持ち、クライアントへは場所と向きだけを送る。
 */
public final class HoldChests {
    private static final int SLOTS = 27;
    /** バニラのチェストの箱。幅 14/16、高さ 14/16。 */
    private static final double HALF_WIDTH = 7.0 / 16.0;
    private static final double HEIGHT = 14.0 / 16.0;
    /** 開いたままでいられる距離。飛行中は人と機体の位置が別々のパケットで届いてずれるので、バニラの 8 より広い。 */
    private static final double KEEP_OPEN = 12.0;
    /** 載る面を探す線の範囲。床面からこれだけ上（段より高く、天井や壁より低い）から、これだけ下まで。 */
    private static final double PROBE_ABOVE = 0.5;
    private static final double PROBE_BELOW = 0.2;
    /** 同期する高さの刻み。整数の配列に載せるための千分率。 */
    private static final float SYNC_Y = 1000.0F;
    private static final String SAVE_KEY = "HoldChests";

    private final AircraftEntity aircraft;
    private final List<Chest> chests = new ArrayList<>();

    HoldChests(AircraftEntity aircraft) {
        this.aircraft = aircraft;
    }

    public boolean isEmpty() {
        return this.chests.isEmpty();
    }

    public List<Chest> all() {
        return this.chests;
    }

    private Optional<GroundVehicleDefinition.Bed> deck() {
        return this.aircraft.getStats().airframe().hold().flatMap(AircraftDefinition.Hold::deck);
    }

    // ------------------------------------------------------------------
    // 手を伸ばす
    // ------------------------------------------------------------------

    /**
     * 貨物室の中の人の視線が最初に当たるチェストの表面（ワールド座標）。{@link Hitboxes#pick} の問い。
     *
     * <p>これが無いと、チェストの向こうの床が人の手の届く距離より遠いだけでクリックが空振りする。十字線が見つける
     * のは機体の箱だけで、チェストは箱ではないからだ。
     */
    @Nullable
    Vec3 pick(Entity looker, Vec3 from, Vec3 to) {
        if (this.chests.isEmpty() || !this.aircraft.holdsInside(looker)) {
            return null;
        }

        Vec3 start = this.toBody(from);
        Vec3 end = this.toBody(to);
        Chest chest = this.inSight(start, end);

        return chest == null ? null : this.toWorld(chest.box().clip(start, end).orElse(start));
    }

    /**
     * チェストへのクリック。素手でも何を持っていても、視線の先にチェストがあれば開く。チェストのアイテムを持って
     * 床を指せば置く（チェストの上でしゃがめば置く側へ回る。バニラと同じ）。レンチは外す。
     *
     * <p>貨物室の中でチェストを持っている間は、置けなくても搭乗へ流さない。床を狙い損ねた手が座席へ座らせるのは、
     * 頼んだことの反対だ。
     */
    InteractionResult interact(Player player, ItemStack held) {
        Optional<GroundVehicleDefinition.Bed> deck = this.deck();

        if (deck.isEmpty() || this.aircraft.isWrecked() || !this.aircraft.holdsInside(player)) {
            return InteractionResult.PASS;
        }

        Vec3 eye = this.toBody(player.getEyePosition());
        Vec3 look = Attitude.toBody(this.attitude(), player.getViewVector(1.0F));
        Chest chest = this.inSight(eye, eye.add(look.scale(player.entityInteractionRange())));
        boolean placing = held.is(Items.CHEST);

        if (chest != null && held.getItem() instanceof WrenchItem) {
            this.take(chest, player);

            return InteractionResult.CONSUME;
        }

        if (chest != null && !(placing && player.isSecondaryUseActive())) {
            player.openMenu(new SimpleMenuProvider((id, inventory, who) -> ChestMenu.threeRows(id, inventory, chest),
                    Component.translatable("container.chest")));

            return InteractionResult.CONSUME;
        }

        if (placing) {
            this.place(player, held, deck.get(), eye, look);

            return InteractionResult.CONSUME;
        }

        return InteractionResult.PASS;
    }

    private void place(Player player, ItemStack held, GroundVehicleDefinition.Bed deck, Vec3 eye, Vec3 look) {
        double along = look.y < -0.05 ? (deck.anchor().y - eye.y) / look.y : -1.0;

        if (along <= 0.0 || along > player.blockInteractionRange()) {
            this.refuse(player);

            return;
        }

        Vec3 on = eye.add(look.scale(along));
        int x = Mth.floor(on.x + 0.5);
        int z = Mth.floor(on.z + 0.5);

        if (Math.abs(x - deck.anchor().x) + HALF_WIDTH > deck.width() * 0.5
                || Math.abs(z - deck.anchor().z) + HALF_WIDTH > deck.length() * 0.5
                || this.occupied(x, z)) {
            this.refuse(player);

            return;
        }

        // バニラのチェストと同じく、前面を置いた人へ向ける。模型の前面は +Z。
        int quarter = Mth.positiveModulo(Math.round((float) (Mth.atan2(eye.x - x, eye.z - z) / Mth.HALF_PI)), 4);
        Chest chest = new Chest(x, this.surface(x, z, deck), z, quarter);

        this.chests.add(chest);
        this.publish();
        this.sound(chest, SoundEvents.WOOD_PLACE, 1.0F);
        held.consume(1, player);
    }

    /**
     * その列で実際に載る面の高さ（機体の軸）。C-130 の床は中央が低く、両脇に段がある（{@code main_3} と
     * {@code main_4}）ので、床の高さ1つでは段の上のチェストが埋まる。機体の箱へ真下に線を下ろして測る。
     */
    private double surface(int x, int z, GroundVehicleDefinition.Bed deck) {
        Vec3 top = this.toWorld(new Vec3(x, deck.anchor().y + PROBE_ABOVE, z));
        Vec3 bottom = this.toWorld(new Vec3(x, deck.anchor().y - PROBE_BELOW, z));
        double highest = Double.NaN;

        for (VehiclePart part : this.aircraft.getParts()) {
            if (part.isPylon()) {
                continue;
            }

            Optional<Vec3> hit = part.clip(top, bottom, 0.0);

            if (hit.isPresent()) {
                double y = this.toBody(hit.get()).y;

                highest = Double.isNaN(highest) ? y : Math.max(highest, y);
            }
        }

        return Double.isNaN(highest) ? deck.anchor().y : highest;
    }

    private void refuse(Player player) {
        player.displayClientMessage(Component.translatable("message.ashvehicles.hold.chest_blocked"), true);
    }

    private boolean occupied(int x, int z) {
        for (Chest chest : this.chests) {
            if (chest.x == x && chest.z == z) {
                return true;
            }
        }

        return false;
    }

    /** 機体の軸で表した線分が最初に当たるチェスト。 */
    @Nullable
    private Chest inSight(Vec3 start, Vec3 end) {
        Chest nearest = null;
        double closest = Double.MAX_VALUE;

        for (Chest chest : this.chests) {
            Optional<Vec3> hit = chest.box().clip(start, end);

            if (hit.isPresent() && start.distanceToSqr(hit.get()) < closest) {
                closest = start.distanceToSqr(hit.get());
                nearest = chest;
            }
        }

        return nearest;
    }

    private void take(Chest chest, Player player) {
        this.dropContents(chest);

        ItemStack item = new ItemStack(Items.CHEST);

        if (!player.addItem(item)) {
            player.drop(item, false);
        }

        this.sound(chest, SoundEvents.WOOD_BREAK, 1.0F);
    }

    /** 機体が失われるとき、全部のチェストを中身ごと床へ出す。バニラのチェスト付きの乗り物と同じゲームルールの下で。 */
    void spill() {
        boolean drops = this.aircraft.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS);

        for (Chest chest : List.copyOf(this.chests)) {
            Vec3 at = this.dropContents(chest);

            if (drops) {
                Containers.dropItemStack(this.aircraft.level(), at.x, at.y, at.z, new ItemStack(Items.CHEST));
            }
        }
    }

    /** チェストを取り除き、中身をその場へ出す。一覧から先に外すので、開いていた画面はこの時点で閉じる側へ回る。 */
    private Vec3 dropContents(Chest chest) {
        Vec3 at = this.centre(chest);
        boolean drops = this.aircraft.level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS);

        this.chests.remove(chest);
        this.publish();

        for (int slot = 0; slot < chest.getContainerSize() && drops; slot++) {
            Containers.dropItemStack(this.aircraft.level(), at.x, at.y, at.z, chest.getItem(slot));
        }

        chest.clearContent();

        return at;
    }

    private void sound(Chest chest, net.minecraft.sounds.SoundEvent event, float volume) {
        Vec3 at = this.centre(chest);

        this.aircraft.level().playSound(null, at.x, at.y, at.z, event, SoundSource.BLOCKS, volume, 0.9F);
    }

    private Vec3 centre(Chest chest) {
        return this.toWorld(new Vec3(chest.x, chest.y + HEIGHT * 0.5, chest.z));
    }

    private Quaternionf attitude() {
        return this.aircraft.getAttitude();
    }

    private Vec3 toBody(Vec3 world) {
        return Attitude.toBody(this.attitude(), world.subtract(this.aircraft.bodyOrigin(1.0F)));
    }

    private Vec3 toWorld(Vec3 body) {
        return this.aircraft.bodyOrigin(1.0F).add(Attitude.toWorld(this.attitude(), body));
    }

    // ------------------------------------------------------------------
    // 同期と保存
    // ------------------------------------------------------------------

    private void publish() {
        this.aircraft.getEntityData().set(AircraftEntity.DATA_CHESTS, this.syncTag());
    }

    /** 場所と向きだけ。描画と手の届く判定にはそれで足り、中身は開いた人のメニューが運ぶ。 */
    private CompoundTag syncTag() {
        int[] spots = new int[this.chests.size() * 4];

        for (int at = 0; at < this.chests.size(); at++) {
            Chest chest = this.chests.get(at);

            spots[at * 4] = chest.x;
            spots[at * 4 + 1] = Math.round(chest.y * SYNC_Y);
            spots[at * 4 + 2] = chest.z;
            spots[at * 4 + 3] = chest.quarter;
        }

        CompoundTag tag = new CompoundTag();
        tag.putIntArray("Spots", spots);

        return tag;
    }

    void loadSync(CompoundTag tag) {
        int[] spots = tag.getIntArray("Spots");

        this.chests.clear();

        for (int at = 0; at + 3 < spots.length; at += 4) {
            this.chests.add(new Chest(spots[at], spots[at + 1] / SYNC_Y, spots[at + 2], spots[at + 3]));
        }
    }

    void save(CompoundTag tag, HolderLookup.Provider registries) {
        if (this.chests.isEmpty()) {
            return;
        }

        ListTag list = new ListTag();

        for (Chest chest : this.chests) {
            CompoundTag saved = new CompoundTag();

            saved.putInt("X", chest.x);
            saved.putFloat("Y", chest.y);
            saved.putInt("Z", chest.z);
            saved.putInt("Quarter", chest.quarter);
            ContainerHelper.saveAllItems(saved, chest.getItems(), registries);
            list.add(saved);
        }

        tag.put(SAVE_KEY, list);
    }

    void load(CompoundTag tag, HolderLookup.Provider registries) {
        this.chests.clear();

        ListTag list = tag.getList(SAVE_KEY, Tag.TAG_COMPOUND);

        for (int at = 0; at < list.size(); at++) {
            CompoundTag saved = list.getCompound(at);
            Chest chest = new Chest(saved.getInt("X"), saved.getFloat("Y"), saved.getInt("Z"), saved.getInt("Quarter"));

            ContainerHelper.loadAllItems(saved, chest.getItems(), registries);
            this.chests.add(chest);
        }

        this.publish();
    }

    /** 床の上の1個。場所は機体の軸の整数、向きは +Y 周りに 90 度の何回分か。 */
    public final class Chest extends SimpleContainer {
        private final int x;
        private final float y;
        private final int z;
        private final int quarter;
        private int viewers;

        private Chest(int x, double y, int z, int quarter) {
            super(SLOTS);
            this.x = x;
            this.y = (float) y;
            this.z = z;
            this.quarter = quarter;
        }

        public int x() {
            return this.x;
        }

        /** 載っている面の高さ（機体の軸）。 */
        public float y() {
            return this.y;
        }

        public int z() {
            return this.z;
        }

        public int quarter() {
            return this.quarter;
        }

        private AABB box() {
            return new AABB(this.x - HALF_WIDTH, this.y, this.z - HALF_WIDTH,
                    this.x + HALF_WIDTH, this.y + HEIGHT, this.z + HALF_WIDTH);
        }

        @Override
        public boolean stillValid(Player player) {
            return !HoldChests.this.aircraft.isRemoved() && HoldChests.this.chests.contains(this)
                    && player.position().distanceToSqr(HoldChests.this.centre(this)) <= KEEP_OPEN * KEEP_OPEN;
        }

        @Override
        public void startOpen(Player player) {
            if (this.viewers++ == 0) {
                HoldChests.this.sound(this, SoundEvents.CHEST_OPEN, 0.5F);
            }
        }

        @Override
        public void stopOpen(Player player) {
            if (--this.viewers == 0 && HoldChests.this.chests.contains(this)) {
                HoldChests.this.sound(this, SoundEvents.CHEST_CLOSE, 0.5F);
            }
        }
    }
}
