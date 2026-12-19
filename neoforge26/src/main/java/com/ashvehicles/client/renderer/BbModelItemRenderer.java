package com.ashvehicles.client.renderer;

import java.util.Map;
import java.util.function.Consumer;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/** A machine or store as an item: its bbmodel, seen from the front quarter and fitted to the slot. */
public class BbModelItemRenderer implements SpecialModelRenderer<Void> {
    private static final Quaternionf VIEW = new Quaternionf()
            .rotateZ(Mth.DEG_TO_RAD * 35.0F)
            .rotateY(Mth.DEG_TO_RAD * -105.0F);
    private static final float FILL = 0.95F;

    private final String folder;
    private final Identifier id;
    private BbModelRenderer.@Nullable Model model;
    private Matrix4f[] posed;
    private final Vector3f centre = new Vector3f();
    private float scale;

    private BbModelItemRenderer(String folder, Identifier id) {
        this.folder = folder;
        this.id = id;
    }

    /** Read on first sight, not at bake time: a hundred models would hold up every reload. */
    private void load() {
        this.model = this.folder.equals("entity")
                ? BbModelRenderer.model(this.folder, this.id) : BbModelRenderer.weaponModel(this.folder, this.id);
        this.posed = new BonePoser(this.model).matrices();

        Vector3f min = new Vector3f(Float.MAX_VALUE);
        Vector3f max = new Vector3f(-Float.MAX_VALUE);
        BbModelPip.measure(this.model, this.posed, VIEW, min, max);

        Vector3f size = new Vector3f(max).sub(min);
        this.centre.set(min).add(max).mul(0.5F);
        this.scale = FILL / Math.max(size.x, Math.max(size.y, size.z));
    }

    @Override
    public void submit(@Nullable Void argument, PoseStack poseStack, SubmitNodeCollector collector, int light,
            int overlay, boolean foil, int outline) {
        if (this.model == null) {
            load();
        }

        if (this.model.bones().isEmpty()) {
            return;
        }

        BbModelRenderer.Model drawn = this.model;
        poseStack.pushPose();
        poseStack.translate(0.5F, 0.5F, 0.5F);
        poseStack.scale(this.scale, this.scale, this.scale);
        poseStack.translate(-this.centre.x, -this.centre.y, -this.centre.z);
        poseStack.mulPose(VIEW);
        collector.submitCustomGeometry(poseStack, RenderTypes.entityCutout(drawn.texture()),
                (pose, consumer) -> BbModelRenderer.draw(drawn, this.posed, pose, consumer, light));
        poseStack.popPose();
    }

    @Override
    public void getExtents(Consumer<Vector3fc> output) {
        output.accept(new Vector3f());
        output.accept(new Vector3f(1.0F));
    }

    @Override
    public @Nullable Void extractArgument(ItemStack stack) {
        return null;
    }

    public record Unbaked(String folder, Identifier id) implements SpecialModelRenderer.Unbaked<Void> {
        public static final MapCodec<Unbaked> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
                        com.mojang.serialization.Codec.STRING.fieldOf("folder").forGetter(Unbaked::folder),
                        Identifier.CODEC.fieldOf("id").forGetter(Unbaked::id))
                .apply(instance, Unbaked::new));

        /** One renderer a model, so that a model is read once. Baking runs in parallel. */
        private static final Map<Unbaked, BbModelItemRenderer> BAKED = new java.util.concurrent.ConcurrentHashMap<>();

        @Override
        public SpecialModelRenderer<Void> bake(BakingContext context) {
            return BAKED.computeIfAbsent(this, one -> new BbModelItemRenderer(one.folder, one.id));
        }

        @Override
        public MapCodec<Unbaked> type() {
            return CODEC;
        }
    }
}
