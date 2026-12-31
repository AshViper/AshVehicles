package com.ashvehicles.loader;

/** Which NeoForge game this jar is running on. Loads nothing from the game, so mixin plugins may ask. */
public final class Game {
    /** 26.1: ResourceLocation is called Identifier there. */
    public static final boolean MODERN =
            Game.class.getClassLoader().getResource("net/minecraft/resources/Identifier.class") != null;

    private Game() {
    }
}
