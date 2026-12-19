package com.ashvehicles.compat.registry;

import java.util.function.Function;
import java.util.function.Supplier;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraftforge.eventbus.api.IEventBus;

/** The NeoForge DeferredRegister surface the mod uses, on top of Forge's. */
public class DeferredRegister<T> {
    private final String modid;
    /** Null for a kind 1.20.1 has no registry for (armor materials): those are just built on first use. */
    private final net.minecraftforge.registries.DeferredRegister<T> forge;

    protected DeferredRegister(net.minecraftforge.registries.DeferredRegister<T> forge, String modid) {
        this.forge = forge;
        this.modid = modid;
    }

    public static <T> DeferredRegister<T> create(ResourceKey<? extends Registry<T>> key, String modid) {
        return new DeferredRegister<>(key == null ? null
                : net.minecraftforge.registries.DeferredRegister.create(key, modid), modid);
    }

    public static Items createItems(String modid) {
        return new Items(net.minecraftforge.registries.DeferredRegister.create(
                net.minecraftforge.registries.ForgeRegistries.ITEMS, modid), modid);
    }

    public static Blocks createBlocks(String modid) {
        return new Blocks(net.minecraftforge.registries.DeferredRegister.create(
                net.minecraftforge.registries.ForgeRegistries.BLOCKS, modid), modid);
    }

    public <I extends T> DeferredHolder<T, I> register(String name, Supplier<? extends I> factory) {
        ResourceLocation id = new ResourceLocation(this.modid, name);
        return new DeferredHolder<>(id, this.forge == null
                ? com.google.common.base.Suppliers.memoize(factory::get)
                : this.forge.register(name, factory));
    }

    public <I extends T> DeferredHolder<T, I> register(String name,
            Function<ResourceLocation, ? extends I> factory) {
        ResourceLocation id = new ResourceLocation(this.modid, name);
        return this.register(name, () -> factory.apply(id));
    }

    public void register(IEventBus bus) {
        if (this.forge != null) {
            this.forge.register(bus);
        }
    }

    public static class Items extends DeferredRegister<Item> {
        private Items(net.minecraftforge.registries.DeferredRegister<Item> forge, String modid) {
            super(forge, modid);
        }

        public <I extends Item> DeferredItem<I> registerItem(String name,
                Function<Item.Properties, ? extends I> factory, Item.Properties properties) {
            return new DeferredItem<>(this.<I>register(name, () -> factory.apply(properties)));
        }

        public <I extends Item> DeferredItem<I> registerItem(String name,
                Function<Item.Properties, ? extends I> factory) {
            return this.registerItem(name, factory, new Item.Properties());
        }

        public DeferredItem<Item> registerSimpleItem(String name, Item.Properties properties) {
            return this.registerItem(name, Item::new, properties);
        }

        public DeferredItem<Item> registerSimpleItem(String name) {
            return this.registerSimpleItem(name, new Item.Properties());
        }

        public DeferredItem<BlockItem> registerSimpleBlockItem(String name, Supplier<? extends Block> block) {
            return this.registerItem(name, properties -> new BlockItem(block.get(), properties));
        }
    }

    public static class Blocks extends DeferredRegister<Block> {
        private Blocks(net.minecraftforge.registries.DeferredRegister<Block> forge, String modid) {
            super(forge, modid);
        }

        public <B extends Block> DeferredBlock<B> registerBlock(String name,
                Function<BlockBehaviour.Properties, ? extends B> factory, BlockBehaviour.Properties properties) {
            return new DeferredBlock<>(this.<B>register(name, () -> factory.apply(properties)));
        }
    }
}
