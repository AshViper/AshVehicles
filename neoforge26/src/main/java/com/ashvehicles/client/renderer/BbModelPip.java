package com.ashvehicles.client.renderer;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import org.joml.Matrix4f;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** A machine's bbmodel turned about its middle inside a rectangle of a screen. */
public class BbModelPip extends PictureInPictureRenderer<BbModelPip.State> {
    public record State(Identifier machine, @Nullable Identifier texture, Quaternionfc view, int x0, int y0,
            int x1, int y1, float scale, @Nullable ScreenRectangle scissorArea, @Nullable ScreenRectangle bounds)
            implements PictureInPictureRenderState {
    }

    public BbModelPip(MultiBufferSource.BufferSource buffers) {
        super(buffers);
    }

    /**
     * @param fit    the widest the machine gets while turning ({@link #across}), so that it keeps one size
     * @param texture a livery's sheet, or null for the model's own
     */
    public static void draw(GuiGraphicsExtractor graphics, Identifier machine, @Nullable Identifier texture,
            Quaternionfc view, float fit, int x0, int y0, int size) {
        ScreenRectangle scissor = graphics.peekScissorStack();
        graphics.submitPictureInPictureRenderState(new State(machine, texture, view, x0, y0, x0 + size, y0 + size,
                (size - 16) / fit, scissor, PictureInPictureRenderState.getBounds(x0, y0, x0 + size, y0 + size,
                        scissor)));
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
        BbModelRenderer.Model model = BbModelRenderer.model("entity", state.machine());
        Matrix4f[] posed = new BonePoser(model).matrices();
        Vector3f min = new Vector3f(Float.MAX_VALUE);
        Vector3f max = new Vector3f(-Float.MAX_VALUE);

        if (!measure(model, posed, state.view(), min, max)) {
            return;
        }

        Vector3f centre = min.add(max).mul(0.5F);
        Minecraft.getInstance().gameRenderer.getLighting().setupFor(Lighting.Entry.ENTITY_IN_UI);
        // The model has y up, the screen y down.
        poseStack.scale(1.0F, -1.0F, 1.0F);
        poseStack.translate(-centre.x, -centre.y, -centre.z);
        poseStack.mulPose(new Matrix4f().rotate(state.view()));
        BbModelRenderer.draw(model, posed, poseStack.last(),
                this.bufferSource.getBuffer(RenderTypes.entityCutout(
                        state.texture() == null ? model.texture() : state.texture())),
                LightCoordsUtil.FULL_BRIGHT);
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
