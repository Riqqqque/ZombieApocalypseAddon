# ZombieApocalypseAddon

This branch builds the NeoForge 26.1.2 port with Java 25 and ModDevGradle.
Use the main branch for the 1.21.1 and 1.20.1 builds. The legacy projects
share source with the older root and cannot build against the 26.1.2 API.

## Build and test

The root build writes the 3.x jar to `build/modrinth`. The JUnit environment
loads NeoForge and the Minecraft registries. Dedicated game tests run separately.

```powershell
.\gradlew.bat clean build --no-daemon --console=plain --warning-mode all
.\gradlew.bat test --tests "*ApocalypseWorldDataTest" --no-daemon
```

CI (`.github/workflows/build.yml`) runs `./gradlew build` plus
`scripts/check-markdown-tables.ps1` against the repo and the live wiki clone.

## Conventions

- Pure logic lives in package-private static helpers (see `SpawnMath`,
  `EventSchedule`, `ConfigValidator`, `StatisticsManager`) so it can be
  unit-tested without a running server. Keep it that way.
- Store global event and statistics data with namespaced `SavedDataType` codecs.
  Preserve the old files when migrating and prefer the new state on restart.
- Command mutating nodes go through `CommandUtil.admin` (permission level 2);
  read-only nodes stay public.
- `Config.set(...)` writes through to the config file; batch changes inside
  `Config.edit(() -> ...)`.
- Feature toggles (`/za <feature> on`) go through `FeaturePresets`: flip the
  switch, enable required dependencies, and repair only values that would
  leave the feature doing nothing. Never overwrite tuned settings.

## Verified invariants (do not regress)

- `/zday set` resets persisted horde/blood-moon scheduling state.
- `/zstats clear` revokes online advancements and queues offline resets.
- Block breaking / placing / towering are independent, off by default.
- Towering never triggers in ordinary ground combat or normal jumps; tower
  riders/roots never spawn inside floors or ceilings; dismounts require
  stable, collision-free, reachable ground.
- Let NeoForge supply the current resource and data pack formats.
- Verify the access transformer preserves offline horse ownership on conversion.
