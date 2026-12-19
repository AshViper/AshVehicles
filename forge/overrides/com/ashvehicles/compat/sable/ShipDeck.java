package com.ashvehicles.compat.sable;

import com.ashvehicles.entity.VehicleEntityBase;

/** Sable does not exist on 1.20.1, so there are no moving decks to ride. */
public final class ShipDeck {
    private ShipDeck() {
    }

    public static void carry(VehicleEntityBase machine) {
    }

    public static void settle(VehicleEntityBase machine) {
    }
}
