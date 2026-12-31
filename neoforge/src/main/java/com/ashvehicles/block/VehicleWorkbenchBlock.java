package com.ashvehicles.block;

import java.util.EnumMap;
import java.util.Map;

import com.ashvehicles.menu.VehicleWorkbenchMenu;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * 車両工廠。触ると5x5の盤面が開く、この MOD で唯一のブロック。
 *
 * <p>持つ物は何も無い。バニラの作業台と同じく盤面は開いている間だけのもので、閉じれば中身は
 * 手元に返る。だから BlockEntity は要らず、ブロックは口を開けるだけの物になる。
 *
 * <p>幅2・高さ2の4マスで1台。模型は {@link Part#MAIN} が全部描き、残りは当たり判定だけを持つ。
 * どのマスを触っても開き、どのマスを壊しても残りが消えて、落ちるのは壊したマスの1個だけ。
 */
public class VehicleWorkbenchBlock extends HorizontalDirectionalBlock {
    public static final MapCodec<VehicleWorkbenchBlock> CODEC = simpleCodec(VehicleWorkbenchBlock::new);
    public static final EnumProperty<Part> PART = EnumProperty.create("part", Part.class);

    private static final Component TITLE = Component.translatable("container.ashvehicles.vehicle_workbench");

    /** 北向きの台の形。模型 models/block/vehicle_workbench.json の座標そのままで、x は -16 から 16、y は 28 まで。 */
    private static final double[][] BOXES = {
            {-16, 13, 0, 16, 16, 16},
            {-1, 0, 1, 15, 13, 15},
            {-14, 4, 2, -1, 6, 14},
            {-9, 6, 6, -2, 10, 10},
            {-15, 0, 1, -13, 13, 3},
            {-15, 0, 13, -13, 13, 15},
            {-16, 16, 13.75, 16, 28, 16},
            {-16, 25, 11, 16, 26, 14},
            {12, 16, 0.5, 16, 19, 4},
            {-15.25, 16, 11.5, -13.25, 21, 13.5}};

    private static final Map<Part, Map<Direction, VoxelShape>> SHAPES = shapes();

    public VehicleWorkbenchBlock(BlockBehaviour.Properties properties) {
        super(properties);
        this.registerDefaultState(this.stateDefinition.any().setValue(FACING, Direction.NORTH)
                .setValue(PART, Part.MAIN));
    }

    @Override
    public MapCodec<? extends VehicleWorkbenchBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, PART);
    }

    @Override
    public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return SHAPES.get(state.getValue(PART)).get(state.getValue(FACING));
    }

    /** 正面を置いた者に向ける。4マスとも空いていなければ置けない。 */
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction facing = context.getHorizontalDirection().getOpposite();
        Level level = context.getLevel();

        for (Part part : Part.values()) {
            BlockPos at = part.from(context.getClickedPos(), facing);

            if (part != Part.MAIN && (!level.isInWorldBounds(at) || !level.getBlockState(at).canBeReplaced(context))) {
                return null;
            }
        }

        return this.defaultBlockState().setValue(FACING, facing);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        if (level.isClientSide) {
            return;
        }

        for (Part part : Part.values()) {
            if (part != Part.MAIN) {
                level.setBlock(part.from(pos, state.getValue(FACING)), state.setValue(PART, part), Block.UPDATE_ALL);
            }
        }
    }

    /** 1マス消えたら台ごと消える。1マスだった頃に置かれた台には連れが居ないので、同じ台の物かを見てから消す。 */
    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState replacement,
            boolean movedByPiston) {
        if (!level.isClientSide && !state.is(replacement.getBlock())) {
            Direction facing = state.getValue(FACING);
            BlockPos main = state.getValue(PART).mainFrom(pos, facing);

            for (Part part : Part.values()) {
                BlockPos at = part.from(main, facing);

                if (level.getBlockState(at) == state.setValue(PART, part)) {
                    level.setBlock(at, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                }
            }
        }

        super.onRemove(state, level, pos, replacement, movedByPiston);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }

        player.openMenu(state.getMenuProvider(level, pos));

        return InteractionResult.CONSUME;
    }

    /**
     * 開く盤面。{@link ContainerLevelAccess} がブロックの位置を握っていて、これが離れたら
     * 盤面が閉じるという判定と、閉じたときに素材を返す先を決める。
     */
    @Override
    protected MenuProvider getMenuProvider(BlockState state, Level level, BlockPos pos) {
        return new SimpleMenuProvider(
                (containerId, inventory, player) -> new VehicleWorkbenchMenu(containerId, inventory,
                        ContainerLevelAccess.create(level, pos)),
                TITLE);
    }

    /** 台の形をマスごとに切り分け、向きごとに回しておく。 */
    private static Map<Part, Map<Direction, VoxelShape>> shapes() {
        Map<Part, Map<Direction, VoxelShape>> shapes = new EnumMap<>(Part.class);

        for (Part part : Part.values()) {
            Map<Direction, VoxelShape> turned = new EnumMap<>(Direction.class);
            double left = part.beside ? -16.0 : 0.0;
            double floor = part.above ? 16.0 : 0.0;

            for (double[] box : BOXES) {
                double x0 = Math.max(box[0] - left, 0.0);
                double y0 = Math.max(box[1] - floor, 0.0);
                double z0 = box[2];
                double x1 = Math.min(box[3] - left, 16.0);
                double y1 = Math.min(box[4] - floor, 16.0);
                double z1 = box[5];

                if (x0 >= x1 || y0 >= y1) {
                    continue;
                }

                turned.merge(Direction.NORTH, Block.box(x0, y0, z0, x1, y1, z1), Shapes::or);
                turned.merge(Direction.EAST, Block.box(16.0 - z1, y0, x0, 16.0 - z0, y1, x1), Shapes::or);
                turned.merge(Direction.SOUTH, Block.box(16.0 - x1, y0, 16.0 - z1, 16.0 - x0, y1, 16.0 - z0),
                        Shapes::or);
                turned.merge(Direction.WEST, Block.box(z0, y0, 16.0 - x1, z1, y1, 16.0 - x0), Shapes::or);
            }

            shapes.put(part, turned);
        }

        return shapes;
    }

    /** 台を成す4マス。beside は正面から見て右の半分、above は上の段。 */
    public enum Part implements StringRepresentable {
        MAIN("main", false, false),
        SIDE("side", true, false),
        MAIN_TOP("main_top", false, true),
        SIDE_TOP("side_top", true, true);

        private final String name;
        private final boolean beside;
        private final boolean above;

        Part(String name, boolean beside, boolean above) {
            this.name = name;
            this.beside = beside;
            this.above = above;
        }

        /** {@link #MAIN} が main にある台の、このマスの位置。 */
        private BlockPos from(BlockPos main, Direction facing) {
            return main.relative(facing.getCounterClockWise(), this.beside ? 1 : 0).above(this.above ? 1 : 0);
        }

        /** このマスが pos にある台の、{@link #MAIN} の位置。 */
        private BlockPos mainFrom(BlockPos pos, Direction facing) {
            return pos.relative(facing.getClockWise(), this.beside ? 1 : 0).below(this.above ? 1 : 0);
        }

        @Override
        public String getSerializedName() {
            return this.name;
        }
    }
}
