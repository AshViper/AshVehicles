package com.ashvehicles.item;

import java.util.List;
import java.util.function.Supplier;

import com.ashvehicles.entity.VehicleEntityBase;
import com.ashvehicles.entity.VehiclePart;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 登録時に紐づけられた機体を、クリックしたブロックの上へプレイヤー向きで設置する。
 *
 * <p>ここで機体と戦車が違うのは向きの付け方だけで、それも1行。どちらも Minecraft が持つ2つの角度では
 * なく姿勢で向きを決めるが、戦車は何かの上に寝ており機体はそうではない。よって {@link #point} だけを
 * フックにし、残り（ブロックを探す、プレイヤーの方を向く、空間を確認する、アイテムを消費する）は共通。
 *
 * <p>例外は艦で、他が「乗る」ところを「浮く」。設置もボートと同じで、開けた水面を右クリックすれば水面
 * に乗り、浅瀬越しにクリックしても底ではなく水面に乗る。{@link #floatsOnWater} と {@link #use} 参照。
 *
 * @param <T> このアイテムが設置する機体
 */
public abstract class VehicleItem<T extends VehicleEntityBase> extends Item {
    /**
     * 箱が世界とどれだけ重なっても「空いている」と見なすか（ブロック）。翼端や履帯が斜面に少し食い込む
     * 程度は許す。実際そうなるので。
     */
    private static final double PLACING_MARGIN = 0.25;

    /** 機体を置ける距離（ブロック）。 */
    private static final double PLACING_RANGE = 24.0;

    /** 地形に空きがあり、どのプレイヤーにも被らないか。 */
    private static boolean fits(VehicleEntityBase vehicle) {
        return vehicle.hasRoomHere(PLACING_MARGIN) && !vehicle.coversPlayer();
    }

    private final Supplier<? extends EntityType<? extends T>> type;

    protected VehicleItem(Supplier<? extends EntityType<? extends T>> type, Properties properties) {
        super(properties);
        this.type = type;
    }

    /**
     * この機体に関する全て（データファイル、ジオメトリ、テクスチャ、アイテムの絵）が見つかる ID。
     * アイテム自身の名前ではなく設置するエンティティから取る。今日は同じ値だが、決めているのは
     * そちらではない。
     */
    public ResourceLocation vehicle() {
        return BuiltInRegistries.ENTITY_TYPE.getKey(this.type.get());
    }

    /** このアイテムの機体を、まだワールドに入れずに作る。アイテムに畳まれていた状態があれば起こす。 */
    @javax.annotation.Nullable
    protected T build(ServerLevel level, Player player, ItemStack held) {
        T vehicle = this.type.get().create(level);
        CustomData saved = held.get(DataComponents.ENTITY_DATA);

        if (vehicle != null && saved != null) {
            EntityType.updateCustomEntityTag(level, player, vehicle, saved);
        }

        return vehicle;
    }

    /**
     * 設置直後の機体を、置いた向きへ向ける。
     *
     * <p>{@code moveTo} は Minecraft が持つ2つの角度しか設定せず、この MOD の向きは全部姿勢で決まるため
     * 必要。これが無いと、どちら向きに置いても機体は真南を向いたままになり、姿勢から配置される当たり判定
     * の箱も一緒に南を向く。
     */
    protected abstract void point(T vehicle, float yaw);

    /**
     * 地面ではなく水面に置く機体か。該当するのは艦だけ。浮く機体はクリックしたブロックの上ではなく
     * ボートと同じ流儀で置かれる。
     */
    protected boolean floatsOnWater() {
        return false;
    }

    /** 1 block/tick を km/h へ。定義ファイルの速度は全部 block/tick。 */
    protected static final float BLOCKS_PER_TICK_TO_KMH = 72.0F;

    /** アイテムのまま見せる諸元の行。定義ファイルから読むだけで、機体を作らない。 */
    protected abstract void specs(List<Component> lines);

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        this.specs(lines);
    }

    /** 諸元の1行。キーは tooltip.ashvehicles.spec.<name>。 */
    protected static void spec(List<Component> lines, String name, Object... args) {
        lines.add(Component.translatable("tooltip.ashvehicles.spec." + name, args).withStyle(ChatFormatting.GRAY));
    }

    /** クリックしたブロックから決まる、機体の原点が置かれる点。ホログラムと実際の設置が同じ答えを使う。 */
    private Vec3 spotOn(Level level, BlockPos clicked, Direction face) {
        BlockPos pos = clicked.relative(face);
        double y = pos.getY();

        // 浅瀬で（水越しに底を）クリックした艦は、その底の上ではなく上の水面に置く。開けた水面へ直接
        // 落とした場合と同じ扱い。深い水ではブロック判定が底を見つけずここは動かない。その場合は
        // {@link #use} が担当する。
        if (this.floatsOnWater()) {
            double surface = waterSurfaceAt(level, pos);

            if (Double.isNaN(surface)) {
                surface = waterSurfaceAt(level, clicked);
            }

            if (!Double.isNaN(surface)) {
                y = surface;
            }
        }

        return new Vec3(pos.getX() + 0.5, y, pos.getZ() + 0.5);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Level level = context.getLevel();
        Vec3 spot = this.spotOn(level, context.getClickedPos(), context.getClickedFace());
        Player player = context.getPlayer();
        float yaw = player == null ? 0.0F : player.getYRot();

        return this.place(level, spot.x, spot.y, spot.z, yaw, player, context.getItemInHand(),
                context.getClickedPos().relative(context.getClickedFace()));
    }

    /** 今右クリックしたら機体が出る点。出る先が無ければ null。 */
    @javax.annotation.Nullable
    public Vec3 previewSpot(Player player) {
        BlockHitResult hit = this.target(player);

        return hit == null ? null : this.spotOn(player.level(), hit.getBlockPos(), hit.getDirection());
    }

    /** ホログラム用の、ワールドに入れない機体を置き場所へ向けて据える。空きがあるかも返す。 */
    public boolean pose(VehicleEntityBase ghost, Vec3 spot, float yaw) {
        @SuppressWarnings("unchecked")
        T vehicle = (T) ghost;
        vehicle.moveTo(spot.x, spot.y, spot.z, yaw, 0.0F);
        this.point(vehicle, yaw);

        return fits(vehicle);
    }

    /** ホログラム用の機体。ワールドには加えない。 */
    @javax.annotation.Nullable
    public VehicleEntityBase ghost(Level level) {
        return this.type.get().create(level);
    }

    /**
     * 腕の届かないブロックを狙って右クリックした時の設置。{@value #PLACING_RANGE} ブロック先まで置ける。
     */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        BlockHitResult hit = this.target(player);

        if (hit == null) {
            return InteractionResultHolder.pass(held);
        }

        Vec3 spot = this.spotOn(level, hit.getBlockPos(), hit.getDirection());
        InteractionResult result = this.place(level, spot.x, spot.y, spot.z, player.getYRot(), player, held,
                hit.getBlockPos());

        if (result == InteractionResult.FAIL) {
            return InteractionResultHolder.fail(held);
        }

        return InteractionResultHolder.sidedSuccess(held, level.isClientSide);
    }

    /** 設置先として狙っているブロック。艦は水面で止まる。届く範囲に無ければ null。 */
    @javax.annotation.Nullable
    private BlockHitResult target(Player player) {
        Vec3 eye = player.getEyePosition();
        BlockHitResult hit = player.level().clip(new ClipContext(eye,
                eye.add(player.getViewVector(1.0F).scale(PLACING_RANGE)), ClipContext.Block.OUTLINE,
                this.floatsOnWater() ? ClipContext.Fluid.ANY : ClipContext.Fluid.NONE, player));

        return hit.getType() == HitResult.Type.BLOCK ? hit : null;
    }

    /** 艦の甲板へ置く。甲板はブロックではないので、視線を艦の当たり箱に当てて場所を決める。 */
    public InteractionResult placeOnDeck(Player player, ItemStack held, VehicleEntityBase ship) {
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getLookAngle().scale(player.entityInteractionRange() + 2.0));
        Vec3 nearest = null;

        for (VehiclePart part : ship.getParts()) {
            Vec3 hit = part.hitbox() == null ? null : part.hitbox().clip(eye, end).orElse(null);

            if (hit != null && (nearest == null || hit.distanceToSqr(eye) < nearest.distanceToSqr(eye))) {
                nearest = hit;
            }
        }

        if (nearest == null) {
            return InteractionResult.PASS;
        }

        return this.place(player.level(), nearest.x, nearest.y + 0.05, nearest.z, player.getYRot(), player, held,
                BlockPos.containing(nearest));
    }

    /**
     * 機体を生成し、向きを付け、形状全体が空いているか確認し、空いていれば追加してアイテムを消費する。
     * 入口2つ（戦車を乗せるブロックと、艦を進水させる水面）で共通。
     */
    private InteractionResult place(Level level, double x, double y, double z, float yaw,
            Player player, ItemStack held, BlockPos event) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return InteractionResult.sidedSuccess(true);
        }

        // 状態ごと畳まれたアイテム（レンチのシフト回収・中ボタンの写し）は、その状態で起こす。居場所と向きは
        // その後に書くので、写した側の向きは持ち越さない。
        T vehicle = this.build(serverLevel, player, held);

        if (vehicle == null) {
            return InteractionResult.FAIL;
        }

        vehicle.moveTo(x, y, z, yaw, 0.0F);
        this.point(vehicle, yaw);

        // 空いている必要があるのは中央ではなく形状全体。今や箱は世界に対して止まるので、翼端や履帯が
        // 斜面に埋まった状態で置けば永久に嵌まる。水は障害ではない。船体は水に「乗る」のではなく
        // 「浸かる」。
        if (!fits(vehicle)) {
            return InteractionResult.FAIL;
        }

        serverLevel.addFreshEntity(vehicle);
        serverLevel.gameEvent(player, GameEvent.ENTITY_PLACE, event);
        held.consume(1, player);

        return InteractionResult.sidedSuccess(false);
    }

    /**
     * そのブロック上の水柱の水面高さ。水が無ければ {@link Double#NaN}。水柱の頂上まで登るので、艦は水中
     * ではなく水面に着く。
     */
    private static double waterSurfaceAt(Level level, BlockPos at) {
        if (!level.getFluidState(at).is(FluidTags.WATER)) {
            return Double.NaN;
        }

        BlockPos.MutableBlockPos cursor = at.mutable();

        while (level.getFluidState(cursor.relative(Direction.UP)).is(FluidTags.WATER)) {
            cursor.move(Direction.UP);
        }

        FluidState top = level.getFluidState(cursor);

        return cursor.getY() + top.getHeight(level, cursor);
    }
}
