package com.ashvehicles.modern;

import com.ashvehicles.client.ImpactEffects;
import com.ashvehicles.client.renderer.SmokeCloud;
import com.ashvehicles.client.ModKeyMappings;
import com.ashvehicles.client.item.GeneratedItemModels;
import com.ashvehicles.client.renderer.BbModelItemRenderer;
import com.ashvehicles.client.renderer.BbModelPip;
import com.ashvehicles.client.ghost.GhostConfig;
import com.ashvehicles.client.particle.BlastStageParticle;
import com.ashvehicles.client.particle.CinderParticle;
import com.ashvehicles.client.particle.CloudLayerParticle;
import com.ashvehicles.client.particle.MotorFlameParticle;
import com.ashvehicles.client.particle.ShockwaveParticle;
import com.ashvehicles.client.particle.SmokeParticle;
import com.ashvehicles.client.particle.SparkParticle;
import com.ashvehicles.client.renderer.CountermeasureRenderer;
import com.ashvehicles.client.renderer.DesignationRenderer;
import com.ashvehicles.client.renderer.EjectedSeatRenderer;
import com.ashvehicles.client.renderer.BbModelRenderer;
import com.ashvehicles.client.renderer.BoneBatches;
import com.ashvehicles.client.renderer.BonePoser;
import com.ashvehicles.client.renderer.BulletRenderer;
import com.ashvehicles.client.screen.VehicleWorkbenchScreen;
import com.ashvehicles.compat.SyncedRecipes;
import com.ashvehicles.registry.ModEntities;
import com.ashvehicles.registry.ModMenus;
import com.ashvehicles.registry.ModParticles;

import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RecipesReceivedEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterParticleProvidersEvent;
import net.neoforged.neoforge.client.event.RegisterPictureInPictureRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.event.RegisterSpecialModelRendererEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/**
 * 1.21.1's AshVehiclesClient, as far as 26.1 has got.
 *
 * <p>shortcut: machines are drawn from their bbmodel (BbModelRenderer), rounds and the drone not at all, there are
 * no far-off ghosts. Each comes back as its class is ported.
 */
final class AshVehicles26Client {
    static void init(IEventBus modBus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        container.registerConfig(ModConfig.Type.CLIENT, GhostConfig.SPEC);
        modBus.addListener((ModConfigEvent.Loading event) -> refresh(event));
        modBus.addListener((ModConfigEvent.Reloading event) -> refresh(event));
        modBus.addListener(AshVehicles26Client::renderers);
        modBus.addListener(AshVehicles26Client::particles);
        modBus.addListener(AshVehicles26Client::keys);
        modBus.addListener(AshVehicles26Client::screens);
        modBus.addListener(GeneratedItemModels::addTo);
        modBus.addListener((RegisterRenderPipelinesEvent event) -> event.registerPipeline(BoneBatches.PIPELINE));
        modBus.addListener((RegisterPictureInPictureRenderersEvent event) ->
                event.register(BbModelPip.State.class, BbModelPip::new));
        modBus.addListener((RegisterSpecialModelRendererEvent event) -> event.register(
                Identifier.fromNamespaceAndPath("ashvehicles", "bbmodel"), BbModelItemRenderer.Unbaked.CODEC));
        NeoForge.EVENT_BUS.addListener((RecipesReceivedEvent event) -> SyncedRecipes.receive(event.getRecipeMap()));
    }

    private static void refresh(ModConfigEvent event) {
        if (event.getConfig().getSpec() == GhostConfig.SPEC) {
            GhostConfig.refresh();
        }
    }

    private static void screens(RegisterMenuScreensEvent event) {
        event.register(ModMenus.VEHICLE_WORKBENCH.get(), VehicleWorkbenchScreen::new);
    }

    private static void renderers(EntityRenderersEvent.RegisterRenderers event) {
        ModEntities.aircraft().values().forEach(type -> event.registerEntityRenderer(type.get(),
                context -> BbModelRenderer.machine(context, aircraft -> aircraft.getStats().model().scale(),
                        (aircraft, partialTick) -> aircraft.stanceSink(partialTick),
                        BonePoser::aircraft)));
        ModEntities.vehicles().values().forEach(type -> event.registerEntityRenderer(type.get(),
                context -> BbModelRenderer.machine(context, vehicle -> vehicle.getStats().model().scale(),
                        (vehicle, partialTick) -> 0.0F, BonePoser::vehicle)));
        event.registerEntityRenderer(ModEntities.BULLET.get(), BulletRenderer::new);
        event.registerEntityRenderer(ModEntities.ROCKET.get(), BbModelRenderer::rocket);
        event.registerEntityRenderer(ModEntities.TARGET_DRONE.get(), BbModelRenderer::drone);
        event.registerEntityRenderer(ModEntities.COUNTERMEASURE.get(), CountermeasureRenderer::new);
        event.registerEntityRenderer(ModEntities.EJECTED_SEAT.get(), EjectedSeatRenderer::new);
        event.registerEntityRenderer(ModEntities.DESIGNATION.get(), DesignationRenderer::new);
    }

    private static void particles(RegisterParticleProvidersEvent event) {
        event.registerSpriteSet(ModParticles.MOTOR_SMOKE.get(),
                sprites -> SmokeCloud.smokeProvider(SmokeParticle.MOTOR));
        event.registerSpriteSet(ModParticles.CONTRAIL.get(),
                sprites -> SmokeCloud.smokeProvider(SmokeParticle.CONTRAIL));
        event.registerSpriteSet(ModParticles.BLAST_SMOKE.get(),
                sprites -> SmokeCloud.smokeProvider(SmokeParticle.BLAST));
        event.registerSpriteSet(ModParticles.CLOUD.get(),
                sprites -> SmokeCloud.smokeProvider(SmokeParticle.CLOUD));
        event.registerSpriteSet(ModParticles.MOTOR_FLAME.get(), MotorFlameParticle::provider);
        event.registerSpriteSet(ModParticles.NUCLEAR_CLOUD.get(),
                sprites -> SmokeParticle.provider(sprites, SmokeParticle.NUCLEAR));
        event.registerSpriteSet(ModParticles.FALLOUT.get(),
                sprites -> SmokeParticle.provider(sprites, SmokeParticle.FALLOUT));
        event.registerSpriteSet(ModParticles.VAPOUR.get(),
                sprites -> SmokeParticle.provider(sprites, SmokeParticle.VAPOUR));
        event.registerSpriteSet(ModParticles.CLOUD_LAYER.get(),
                sprites -> CloudLayerParticle.provider(sprites, CloudLayerParticle.DRIFT));
        event.registerSpriteSet(ModParticles.NUCLEAR_LAYER.get(),
                sprites -> CloudLayerParticle.provider(sprites, CloudLayerParticle.BURNING));
        event.registerSpriteSet(ModParticles.BLAST.get(), sprites -> SmokeCloud.blastProvider());
        event.registerSpriteSet(ModParticles.FIRE.get(), sprites -> SmokeCloud.flameProvider());
        event.registerSpriteSet(ModParticles.DEBRIS.get(), ImpactEffects::debrisProvider);
        event.registerSpriteSet(ModParticles.BLAST_STAGE.get(), BlastStageParticle::provider);
        event.registerSpriteSet(ModParticles.CINDER.get(),
                sprites -> CinderParticle.provider(sprites, CinderParticle.EMBER));
        event.registerSpriteSet(ModParticles.RUBBLE.get(),
                sprites -> CinderParticle.provider(sprites, CinderParticle.RUBBLE));
        event.registerSpriteSet(ModParticles.SHOCKWAVE.get(), ShockwaveParticle::provider);
        event.registerSpriteSet(ModParticles.NUCLEAR_WAVE.get(), ShockwaveParticle::nuclear);
        event.registerSpriteSet(ModParticles.SPARK.get(), sprites -> SparkParticle.provider(sprites, true));
    }

    private static void keys(RegisterKeyMappingsEvent event) {
        event.registerCategory(ModKeyMappings.ALL[0].getCategory());

        for (KeyMapping mapping : ModKeyMappings.ALL) {
            event.register(mapping);
        }
    }

    private AshVehicles26Client() {
    }
}
