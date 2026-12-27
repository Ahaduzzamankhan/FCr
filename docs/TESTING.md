# Testing

FCR has two test layers.

## 1. Automated tests (no game needed)

`gradle test` runs 30 JUnit 6 tests against the pure-Java core:

- `TaskSchedulerEquivalenceTest` — random operation sequences (add, cancel, camera move, poll) compare
  the heap scheduler with the reference linear scan for quotas 0, 1, 2 and 4. Poll order must be
  identical, cancelled tasks must never be returned, and both queues must drain to empty.
- `VisibilityMaskFloodTest` — compares the bitmask flood fill with the reference vanilla flood fill
  for densities 0–100% (30 random patterns each) and for structured terrain (ground with tunnel,
  hollow room, open-top box with pillar, checkerboard, single open cell). The result must be a
  symmetric 6x6 table and equal to the reference.
- `FrameSnapshotCacheTest` — identity keys, epoch clearing, bounded size, hit/miss counts.
- `FcrConfigTest` — defaults, invalid/out-of-range values, save/load round trip, module switch.
- `ModuleRegistryTest` — vanilla, Sodium, unknown foreign renderer, config-off, runtime error
  disable-once, respect-other-renderers toggle.
- `RendererDetectorTest` — renderer and optimization-mod detection with a fake mod list.
- `FrameStatsTest` — average FPS, 1% low FPS, invalid frames, reset, backoff policy.
- `BenchmarkRecorderTest` — CSV header/column count, one row per sample window, counter deltas.
- `RendererOwnershipTest` — primary renderer OFF keeps the previous renderer; ON with vanilla takes
  ownership; ON with Sodium needs a verified APPLIED takeover, falls back on pending/unsupported
  or missing reports; disabled required modules block ownership; non-rendering capabilities
  (Iris, C2ME, ImmediatelyFast) are preserved; module gating follows the resolved ownership.
- `RendererOverrideJarTest` — the generated companion mod metadata contains only the overlapping
  Sodium-family options (`mixin.core`, `mixin.features.render.world`,
  `mixin.features.render.entity`, `mixin.features.render.immediate`,
  `mixin.features.render.particle`, `mixin.features.render.gui`) and keeps the Sodium options GUI,
  texture animations and workarounds groups enabled.
- `FcrConfigTest` — includes default OFF and persistence of `renderer.primary`.

## 1.1 Primary renderer ownership checks

Offline validation covers the ownership planner, takeover reports, config persistence, override
JAR generation and module gating. The in-game toggle, Sodium-family companion override, GUI
status and frame ownership hook are **not** run automatically; the user tests those manually.
No in-game test or benchmark is part of this validation.

## 2. Micro benchmark tool

`gradle fcrMicroBench` runs `dev.fcr.benchmark.BenchmarkTool`:

- queue: 120 batches x 600 tasks (35% recompiles), 5 rounds, median; verifies poll order equals the
  reference before timing.
- visibility: 4 densities x 8 patterns, 400 resolves per round, 5 rounds, median; verifies mask
  equality before timing.
- snapshots: 400 chunks x 9 sections x 20 frames, 5 rounds; reference copies every lookup, FCR
  copies once per chunk per epoch; verifies equal content.

Output: console table plus `build/fcr-benchmarks/micro-benchmark.csv`.

## 3. In-game runs

Run through `gradle runClient` with the copied save `run/saves/New World` and `benchmark.mode=true`
in `run/config/fcr.properties`. Results are written to `run/config/fcr/benchmarks/`.

Runs done on this machine (Intel HD Graphics 530 integrated graphics, 4 logical processors, 2 GB
dev heap, render distance 5, 1280x720 window):

1. **Sodium 0.9.4 + Sodium Extra 0.9.10 + Lithium 0.27.1 + ModMenu 22.0.0-rc.3 + FCR 1.0.0**
   (jars in `run/mods`). Log confirmed 59 mods loaded, FCR detected `terrain renderer: sodium` and
   disabled the seven vanilla-pipeline modules, kept `frustumReuse` and `profiling`. The world
   loaded, the benchmark ran for 25 s and wrote a CSV (`docs/measurements/sodium-0.9.4-fcr-benchmark.csv`).
   No FCR or mixin errors in the log.
2. **Vanilla renderer + FCR only** (`run/mods` empty). All eight modules enabled. The log confirms
   every mixin applied without errors, the world loaded and the benchmark CSV was written.
3. **Vanilla renderer + FCR with optimizations off** (benchmark sampling only). Baseline for
   comparison with run 2 under the same world, settings and hardware.

See `docs/BENCHMARKS.md` for the numbers and their limits.
