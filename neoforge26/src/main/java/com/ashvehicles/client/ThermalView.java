package com.ashvehicles.client;

/** shortcut: stands in on 26.1, where post effects work differently: no thermal picture. Delete once it is ported. */
public final class ThermalView {
    public static boolean isWhiteHot() {
        return false;
    }

    public static boolean isShowing() {
        return false;
    }

    public static void togglePolarity() {
    }

    private ThermalView() {
    }
}
