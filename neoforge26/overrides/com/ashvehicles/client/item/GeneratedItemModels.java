package com.ashvehicles.client.item;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.ashvehicles.AshVehicles;
import com.ashvehicles.registry.ModItems;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackCompatibility;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.world.flag.FeatureFlagSet;
import net.neoforged.neoforge.event.AddPackFindersEvent;
import org.jspecify.annotations.Nullable;

/**
 * 26.1's version: an item needs a client item definition (items/&lt;id&gt;.json) here, so one is generated for
 * every item of the mod. A machine or a store is drawn from its bbmodel (BbModelItemRenderer); the others use
 * their ordinary model.
 */
public final class GeneratedItemModels {
    private static final String NAME = AshVehicles.MODID + "/generated_item_models";

    private static final String SHOWN = """
            {
              "gui_light": "front",
              "textures": { "particle": "minecraft:block/iron_block" },
              "display": {
                "ground": { "translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5] },
                "head": { "rotation": [0, 180, 0], "translation": [0, 13, 7] },
                "thirdperson_righthand": { "rotation": [0, -90, 55], "translation": [0, 4, 0.5], "scale": [0.85, 0.85, 0.85] },
                "firstperson_righthand": { "rotation": [0, -90, 25], "translation": [1.13, 3.2, 1.13], "scale": [0.68, 0.68, 0.68] },
                "fixed": { "rotation": [0, 180, 0] }
              }
            }
            """;

    private static Map<Identifier, byte[]> files;

    private GeneratedItemModels() {
    }

    public static void addTo(AddPackFindersEvent event) {
        if (event.getPackType() != PackType.CLIENT_RESOURCES) {
            return;
        }

        PackLocationInfo where = new PackLocationInfo(NAME,
                Component.literal("AshVehicles generated item models"), PackSource.BUILT_IN, Optional.empty());
        Pack.Metadata about = new Pack.Metadata(
                Component.literal("Item models"), PackCompatibility.COMPATIBLE, FeatureFlagSet.of(), List.of(), true);
        Pack pack = new Pack(where, new Pack.ResourcesSupplier() {
            @Override
            public PackResources openPrimary(PackLocationInfo location) {
                return new Models(location);
            }

            @Override
            public PackResources openFull(PackLocationInfo location, Pack.Metadata metadata) {
                return new Models(location);
            }
        }, about, new PackSelectionConfig(true, Pack.Position.TOP, true));

        event.addRepositorySource(packs -> packs.accept(pack));
    }

    private static synchronized Map<Identifier, byte[]> files() {
        if (files == null) {
            Map<Identifier, byte[]> built = new HashMap<>();
            Set<String> ours = Stream.of(ModItems.aircraft(), ModItems.vehicles(), ModItems.weapons(),
                            ModItems.racks(), ModItems.equipment())
                    .flatMap(items -> items.keySet().stream())
                    .map(Identifier::getNamespace)
                    .collect(Collectors.toSet());
            ours.add(AshVehicles.MODID);

            for (Identifier id : BuiltInRegistries.ITEM.keySet()) {
                if (ours.contains(id.getNamespace())) {
                    put(built, id, "items/", "{\"model\":{\"type\":\"minecraft:model\",\"model\":\""
                            + id.getNamespace() + ":item/" + id.getPath() + "\"}}");
                }
            }

            drawn(built, "entity", ModItems.aircraft().keySet());
            drawn(built, "entity", ModItems.vehicles().keySet());
            drawn(built, "weapon", ModItems.weapons().keySet());
            drawn(built, "rack", ModItems.racks().keySet());
            drawn(built, "equipment", ModItems.equipment().keySet());
            files = Map.copyOf(built);
        }

        return files;
    }

    private static void drawn(Map<Identifier, byte[]> built, String folder, Set<Identifier> ids) {
        for (Identifier id : ids) {
            put(built, id, "items/", "{\"model\":{\"type\":\"minecraft:special\",\"base\":\""
                    + id.getNamespace() + ":item/" + id.getPath()
                    + "\",\"model\":{\"type\":\"ashvehicles:bbmodel\",\"folder\":\"" + folder
                    + "\",\"id\":\"" + id + "\"}}}");
            put(built, id, "models/item/", SHOWN);
        }
    }

    private static void put(Map<Identifier, byte[]> built, Identifier id, String directory, String json) {
        built.put(Identifier.fromNamespaceAndPath(id.getNamespace(), directory + id.getPath() + ".json"),
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static final class Models implements PackResources {
        private final PackLocationInfo where;

        private Models(PackLocationInfo where) {
            this.where = where;
        }

        @Override
        public @Nullable IoSupplier<InputStream> getRootResource(String... path) {
            return null;
        }

        @Override
        public @Nullable IoSupplier<InputStream> getResource(PackType type, Identifier location) {
            byte[] file = type == PackType.CLIENT_RESOURCES ? files().get(location) : null;

            return file == null ? null : () -> new ByteArrayInputStream(file);
        }

        @Override
        public void listResources(PackType type, String namespace, String directory, ResourceOutput output) {
            if (type == PackType.CLIENT_RESOURCES) {
                files().forEach((location, file) -> {
                    if (location.getNamespace().equals(namespace)
                            && location.getPath().startsWith(directory + "/")) {
                        output.accept(location, () -> new ByteArrayInputStream(file));
                    }
                });
            }
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return type == PackType.CLIENT_RESOURCES
                    ? files().keySet().stream().map(Identifier::getNamespace).collect(Collectors.toSet())
                    : Set.of();
        }

        @Override
        public <T> @Nullable T getMetadataSection(MetadataSectionType<T> type) {
            return null;
        }

        @Override
        public PackLocationInfo location() {
            return this.where;
        }

        @Override
        public void close() {
        }
    }
}
