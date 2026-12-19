package com.ashvehicles.compat.event;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Forge's one event with a phase, re-posted as the Pre and Post events the shared sources listen for. */
@Mod.EventBusSubscriber(modid = "ashvehicles")
public final class TickBridge {
    private TickBridge() {
    }

    @SubscribeEvent
    public static void server(TickEvent.ServerTickEvent event) {
        MinecraftForge.EVENT_BUS.post(event.phase == TickEvent.Phase.START
                ? new ServerTickEvent.Pre(event.getServer())
                : new ServerTickEvent.Post(event.getServer()));
    }

    @SubscribeEvent
    public static void level(TickEvent.LevelTickEvent event) {
        MinecraftForge.EVENT_BUS.post(event.phase == TickEvent.Phase.START
                ? new LevelTickEvent.Pre(event.level)
                : new LevelTickEvent.Post(event.level));
    }

    @SubscribeEvent
    public static void player(TickEvent.PlayerTickEvent event) {
        MinecraftForge.EVENT_BUS.post(event.phase == TickEvent.Phase.START
                ? new PlayerTickEvent.Pre(event.player)
                : new PlayerTickEvent.Post(event.player));
    }

    @Mod.EventBusSubscriber(modid = "ashvehicles", value = Dist.CLIENT)
    public static final class Client {
        @SubscribeEvent
        public static void client(TickEvent.ClientTickEvent event) {
            MinecraftForge.EVENT_BUS.post(event.phase == TickEvent.Phase.START
                    ? new ClientTickEvent.Pre()
                    : new ClientTickEvent.Post());
        }

        @SubscribeEvent
        public static void frame(TickEvent.RenderTickEvent event) {
            if (event.phase == TickEvent.Phase.START) {
                MinecraftForge.EVENT_BUS.post(new RenderFrameEvent.Pre(event.renderTickTime));
            }
        }
    }
}
