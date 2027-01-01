# Changes since 1.0.1

## Added

### Platforms
- NeoForge 26.1 support in the same jar (main features only).

### Aircraft
- MiG-35, A-129, AMX, C.202, CR.42, G.55, G.91, M-346, MB-339, SM.79 and more (over 30 new aircraft).

### Ground vehicles
- Type 10, Type 90, Type 16, Type 87, M1A2, Gepard, KF41, OTOMATIC.
- ADATS, A7V, Flak 36, BMP-1TS, FV721 Fox, Maus, Jagdtiger, more tanks and other vehicles.
- Remote or roof machine guns on the KF41, Leopard 2A6, M1A2, M4 Sherman, Merkava, OF-40, T-90M, Type 10 and Type 90, operated from their own seat.

### Ships (still in development)
- DDG-125 (bridge interior, VLS with SM-2, CIWS and autocannon stations, wake foam, rudder steering with heel, navigation lights).
- CVN-73 carrier with deck layout, elevators, catapult and arresting wires.
- Yamato, Missouri, Nelson, and the LCU Mk10 and LCU 1610 landing craft with bow ramps.
- Ship engine telegraph.

### Weapons and gameplay
- Many new weapons.
- War Thunder style ground vehicle damage: armour plates and penetration (rounds that do not pierce do no damage), engine, track, gun and turret modules, ammo rack detonation, shot-off tracks and barrels, bullet marks and engine smoke.
- Technology tree for vehicle recipes, and nation tabs in the creative tab.
- Team deathmatch: annihilation mode and a limit on vehicle kinds.
- Placement hologram for vehicle items.
- Turret machine guns show their reload status on the HUD.

### Visuals and sound
- Vehicle shadows that follow the hitboxes, jet exhaust heat haze.
- Underwing stores follow variable-sweep wings.
- Track rolling sounds and era-based reload sounds.

## Changed
- One jar now covers Forge 1.20.1 and NeoForge 1.21.1.
- Fixed-wing aircraft are limited to 8 G unless the limiter is released by holding the airbrake.
- Switching ammunition skips types you are not carrying.
- New vehicle workbench model, two blocks wide and two high.
- Quieter engine sounds; several aircraft models and liveries refreshed; wrecks reworked; aircraft hitboxes rewritten.
- Tracks have their own axles, and the BMD-4 gets back its missing road wheel.

## Performance
- Much better frame rate with many machines or ships in view (instanced drawing, including with shader packs).
- Cheaper navigation lights.

## Fixed
- View shaking under mouse aim.
- HUD under shader packs on 1.20.1.
- Aircraft sinking into the carrier deck.
- Definition sync failing on the 2 MiB NBT limit.

## Removed
- Laser weapons, countermeasure pods, most weapon racks, and the c2me dependency.
