# Changelog

## 1.0.5 (2026-12-31)

### Added
- Aegis destroyer DDG-125: bridge interior, VLS with the SM-2, CIWS and autocannon stations, wake foam, rudder steering with heel, navigation lights.
- CVN-73 and Yamato (ships are still in development; DDG-125, CVN-73 and Yamato are listed).
- A-129, AMX, C.202, CR.42, G.55, G.91, M-346, MB-339 and SM.79.
- Type 10, Type 90, Type 16, Type 87, M1A2, Gepard, KF41, OTOMATIC and further tanks and other ground vehicles.
- More weapons.

## 1.0.3 (2026-12-30)

### Added
- NeoForge 26.1 support in the same jar (main features only).
- MiG-35, 24 more aircraft and 36 weapons.
- Technology tree for vehicle recipes, nation tabs in the creative tab.
- Team deathmatch: annihilation mode and a limit on vehicle kinds.
- Vehicle shadows that follow the hitboxes, jet exhaust heat haze.
- Underwing stores follow variable-sweep wings.

### Changed
- One jar now covers Forge 1.20.1 and NeoForge 1.21.1.
- New vehicle workbench model, two blocks wide and two high.
- Quieter engine sounds; several aircraft models and liveries refreshed; wrecks reworked.

### Fixed
- View shaking under mouse aim.
- HUD under shader packs on 1.20.1.

### Removed
- Laser weapons, countermeasure pods, most racks, and the c2me dependency.

## 1.0.1 (2026-12-17)

### Fixed
- On Forge 1.20.1, running together with SuperChunk (its VMP player-watching mixin, priority 1050) crashed on world creation because `FlightChunkCentreMixin` failed to apply.
  - Raised the mixin priority to 1100 so it can inject into the method VMP has merged.
  - Added `require = 0` to the three `@Redirect`s so the game still starts if VMP removes a targeted call. In that case only the "load where the pilot is heading" behaviour stops working.
- NeoForge 1.21.1 is unchanged.

## 1.0.0
- Initial release.
