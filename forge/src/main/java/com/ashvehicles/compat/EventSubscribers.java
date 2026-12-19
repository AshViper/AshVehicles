package com.ashvehicles.compat;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.function.Consumer;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.event.IModBusEvent;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.forgespi.language.ModFileScanData;
import org.objectweb.asm.Type;

/**
 * Registers every {@link EventBusSubscriber} class of the mod, sending mod bus events to the mod bus and the
 * rest to the game bus. Forge's own annotation takes one bus per class; the shared classes mix both.
 */
public final class EventSubscribers {
    private EventSubscribers() {
    }

    public static void register(String modid, IEventBus modBus) {
        Type wanted = Type.getType(EventBusSubscriber.class);
        int classes = 0;

        for (ModFileScanData.AnnotationData found : ModList.get().getModFileById(modid).getFile().getScanResult()
                .getAnnotations()) {
            if (!wanted.equals(found.annotationType()) || !onThisSide(found.annotationData().get("value"))) {
                continue;
            }

            try {
                Class<?> type = Class.forName(found.clazz().getClassName(), true,
                        EventSubscribers.class.getClassLoader());

                classes++;

                for (Method method : type.getDeclaredMethods()) {
                    add(method, modBus);
                }
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("Cannot subscribe " + found.clazz().getClassName(), e);
            }
        }

        com.mojang.logging.LogUtils.getLogger().info("{} subscribed {} classes", modid, classes);
    }

    /** Read from the scan data, so a client-only class is never loaded on a server. */
    private static boolean onThisSide(Object sides) {
        return !(sides instanceof List<?> list) || list.stream().anyMatch(side ->
                side.toString().contains(FMLEnvironment.dist.name())
                        || side instanceof net.minecraftforge.fml.loading.moddiscovery.ModAnnotation.EnumHolder holder
                                && holder.getValue().equals(FMLEnvironment.dist.name()));
    }

    @SuppressWarnings("unchecked")
    private static void add(Method method, IEventBus modBus) {
        SubscribeEvent subscribe = method.getAnnotation(SubscribeEvent.class);

        if (subscribe == null || !Modifier.isStatic(method.getModifiers())) {
            return;
        }

        Class<Event> event = (Class<Event>) method.getParameterTypes()[0];
        IEventBus bus = IModBusEvent.class.isAssignableFrom(event) ? modBus : MinecraftForge.EVENT_BUS;
        method.setAccessible(true);
        Consumer<Event> call = posted -> {
            try {
                method.invoke(null, posted);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(method.toString(), e);
            }
        };
        bus.addListener(subscribe.priority(), subscribe.receiveCanceled(), event, call);
    }
}
