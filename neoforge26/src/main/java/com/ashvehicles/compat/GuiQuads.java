package com.ashvehicles.compat;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import org.joml.Matrix3x2f;

/**
 * 1.21.1's {@code bufferSource().getBuffer(RenderType.gui())}: coloured quads, a corner at a time. 26.1 draws the
 * GUI later, from a list of elements, so every fourth corner hands one over.
 */
public final class GuiQuads {
    private final GuiGraphicsExtractor graphics;
    private final float[] at = new float[8];
    private final int[] colours = new int[4];
    private Matrix3x2f pose;
    private int corners;

    public GuiQuads(GuiGraphicsExtractor graphics) {
        this.graphics = graphics;
    }

    public GuiQuads addVertex(Matrix3x2f pose, float x, float y, float z) {
        this.pose = pose;
        this.at[this.corners * 2] = x;
        this.at[this.corners * 2 + 1] = y;
        return this;
    }

    public void setColor(int colour) {
        this.colours[this.corners++] = colour;

        if (this.corners == 4) {
            this.graphics.submitGuiElementRenderState(new Quad(new Matrix3x2f(this.pose), this.at.clone(),
                    this.colours.clone(), this.graphics.peekScissorStack()));
            this.corners = 0;
        }
    }

    private record Quad(Matrix3x2f pose, float[] at, int[] colours, ScreenRectangle scissorArea)
            implements GuiElementRenderState {
        @Override
        public void buildVertices(VertexConsumer consumer) {
            for (int corner = 0; corner < 4; corner++) {
                consumer.addVertexWith2DPose(this.pose, this.at[corner * 2], this.at[corner * 2 + 1])
                        .setColor(this.colours[corner]);
            }
        }

        @Override
        public RenderPipeline pipeline() {
            return RenderPipelines.GUI;
        }

        @Override
        public TextureSetup textureSetup() {
            return TextureSetup.noTexture();
        }

        @Override
        public ScreenRectangle bounds() {
            float left = Math.min(Math.min(this.at[0], this.at[2]), Math.min(this.at[4], this.at[6]));
            float top = Math.min(Math.min(this.at[1], this.at[3]), Math.min(this.at[5], this.at[7]));
            float right = Math.max(Math.max(this.at[0], this.at[2]), Math.max(this.at[4], this.at[6]));
            float bottom = Math.max(Math.max(this.at[1], this.at[3]), Math.max(this.at[5], this.at[7]));
            ScreenRectangle bounds = new ScreenRectangle((int) Math.floor(left), (int) Math.floor(top),
                    (int) Math.ceil(right - left) + 1, (int) Math.ceil(bottom - top) + 1)
                    .transformMaxBounds(this.pose);

            return this.scissorArea == null ? bounds : this.scissorArea.intersection(bounds);
        }
    }
}
