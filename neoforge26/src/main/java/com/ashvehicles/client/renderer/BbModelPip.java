package com.ashvehicles.client.renderer;

import com.ashvehicles.entity.AircraftEntity;
import com.ashvehicles.entity.GroundVehicleEntity;
import com.ashvehicles.entity.VehicleEntityBase;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix3x2f;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * A machine's bbmodel inside a rectangle of a screen. A transform here maps model units into 1.21.1's GUI frame
 * after its {@code scale(s, s, -s)}: blocks about the rectangle's middle, x right, y down.
 */
public class BbModelPip extends PictureInPictureRenderer<BbModelPip.State> {
    public record State(BbModelRenderer.Model model, Matrix4f[] posed, Identifier texture, Matrix4f transform,
            int x0, int y0, int x1, int y1, float scale, Matrix3x2f pose, @Nullable ScreenRectangle scissorArea,
            @Nullable ScreenRectangle bounds) implements PictureInPictureRenderState {
    }

    public BbModelPip(MultiBufferSource.BufferSource buffers) {
        super(buffers);
    }

    private static void submit(GuiGraphicsExtractor graphics, BbModelRenderer.Model model, Matrix4f[] posed,
            @Nullable Identifier texture, Matrix4f transform, float scale, int x0, int y0, int x1, int y1) {
        Matrix3x2f pose = new Matrix3x2f(graphics.pose());
        ScreenRectangle scissor = graphics.peekScissorStack();
        graphics.submitPictureInPictureRenderState(new State(model, posed,
                texture == null ? model.texture() : texture, transform, x0, y0, x1, y1, scale, pose, scissor,
                PictureInPictureRenderState.getBounds(x0, y0, x1, y1, scissor)));
    }

    /**
     * A machine turned about its middle.
     *
     * @param fit     the widest it gets while turning ({@link #across}), so that it keeps one size
     * @param texture a livery's sheet, or null for the model's own
     */
    public static void turntable(GuiGraphicsExtractor graphics, Identifier machine, @Nullable Identifier texture,
            Quaternionfc view, float fit, int x0, int y0, int size) {
        BbModelRenderer.Model model = BbModelRenderer.model("entity", machine);
        Matrix4f[] posed = new BonePoser(model).matrices();
        Vector3f min = new Vector3f(Float.MAX_VALUE);
        Vector3f max = new Vector3f(-Float.MAX_VALUE);

        if (fit > 0.0F && measure(model, posed, view, min, max)) {
            Vector3f centre = min.add(max).mul(0.5F);
            // The turntable's view has y up.
            Matrix4f transform = new Matrix4f().scale(1.0F, -1.0F, -1.0F)
                    .translate(-centre.x, -centre.y, -centre.z).rotate(view);
            submit(graphics, model, posed, texture, transform, (size - 16) / fit, x0, y0, x0 + size, y0 + size);
        }
    }

    /**
     * A machine as it stands (turrets, gear and all).
     *
     * @param turn  maps the entity's own space (blocks, y up) into the rectangle's frame
     * @param scale pixels per block
     */
    public static void machine(GuiGraphicsExtractor graphics, VehicleEntityBase machine, float partialTick,
            Matrix4f turn, float scale, int x0, int y0, int x1, int y1) {
        Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(machine.getType());
        BbModelRenderer.Model model = BbModelRenderer.model("entity", id);
        BonePoser poser = new BonePoser(model);
        float size;

        if (machine instanceof AircraftEntity aircraft) {
            BonePoser.aircraft(poser, aircraft, partialTick);
            size = aircraft.getStats().model().scale();
        } else {
            BonePoser.vehicle(poser, (GroundVehicleEntity) machine, partialTick);
            size = ((GroundVehicleEntity) machine).getStats().model().scale();
        }

        Matrix4f transform = new Matrix4f(turn).rotate(machine.getAttitude(partialTick))
                .rotate(Axis.YP.rotationDegrees(180.0F)).scale(size);
        submit(graphics, model, poser.matrices(), null, transform, scale, x0, y0, x1, y1);
    }

    /** The largest side of the machine's box over a turn of the turntable; 0 without a model. */
    public static float across(Identifier machine, java.util.function.Function<Integer, Quaternionfc> views) {
        BbModelRenderer.Model model = BbModelRenderer.model("entity", machine);
        Matrix4f[] posed = new BonePoser(model).matrices();
        float largest = 0.0F;

        for (int step = 0; step < 12; step++) {
            Vector3f min = new Vector3f(Float.MAX_VALUE);
            Vector3f max = new Vector3f(-Float.MAX_VALUE);

            if (measure(model, posed, views.apply(step), min, max)) {
                Vector3f size = max.sub(min);
                largest = Math.max(largest, Math.max(size.x, Math.max(size.y, size.z)));
            }
        }

        return largest;
    }

    static boolean measure(BbModelRenderer.Model model, Matrix4f[] posed, Quaternionfc view, Vector3f min,
            Vector3f max) {
        Vector3f at = new Vector3f();
        boolean any = false;

        for (int bone = 0; bone < posed.length; bone++) {
            for (BbModelRenderer.Quad quad : model.bones().get(bone).quads) {
                for (Vector3f corner : quad.at()) {
                    view.transform(posed[bone].transformPosition(corner, at));
                    min.min(at);
                    max.max(at);
                    any = true;
                }
            }
        }

        return any;
    }

    @Override
    public Class<State> getRenderStateClass() {
        return State.class;
    }

    @Override
    protected void renderToTexture(State state, PoseStack poseStack) {
        Minecraft.getInstance().gameRenderer.getLighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
        poseStack.mulPose(state.transform());
        BbModelRenderer.draw(state.model(), state.posed(), poseStack.last(),
                this.bufferSource.getBuffer(RenderTypes.entityCutout(state.texture())), LightCoordsUtil.FULL_BRIGHT);
    }

    @Override
    protected float getTranslateY(int height, int guiScale) {
        return height / 2.0F;
    }

    @Override
    protected String getTextureLabel() {
        return "ashvehicles bbmodel";
    }
}
