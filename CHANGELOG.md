# Changelog

## 1.0.1 (2026-12-17)

### Fixed
- On Forge 1.20.1, running together with SuperChunk (its VMP player-watching mixin, priority 1050) crashed on world creation because `FlightChunkCentreMixin` failed to apply.
  - Raised the mixin priority to 1100 so it can inject into the method VMP has merged.
  - Added `require = 0` to the three `@Redirect`s so the game still starts if VMP removes a targeted call. In that case only the "load where the pilot is heading" behaviour stops working.
- NeoForge 1.21.1 is unchanged.

## 1.0.0
- Initial release.
