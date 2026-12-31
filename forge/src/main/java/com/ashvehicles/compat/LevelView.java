package com.ashvehicles.compat;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4f;

/**
 * The camera rotation at a render stage. Forge 1.20.1 posts AFTER_LEVEL with the projection matrix in
 * getPoseStack(), so that stage gets the one kept from earlier in the same frame.
 */
@Mod.EventBusSubscriber(modid = "ashvehicles", value = Dist.CLIENT)
public final class LevelView {
    private static final Matrix4f ROTATION = new Matrix4f();

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void keep(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            ROTATION.set(event.getPoseStack().last().pose());
        }
    }

    public static Matrix4f of(RenderLevelStageEvent event) {
        return event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL
                ? new Matrix4f(ROTATION)
                : event.getPoseStack().last().pose();
    }

    private LevelView() {
    }
}
