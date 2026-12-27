# FCR — Fast Chunk Renderer

FCR is a client-side Fabric performance mod for **Minecraft Java Edition 26.4.1** (Java 25).
It is written in Java only, uses narrow Mixins, and does not replace the renderer.

Source code: <https://github.com/Ahaduzzamankhan/FCr>

FCR measures first and optimizes second. Every optimization is a separate module with its own
config switch. A module can be disabled by config, by a conflict with another mod, or
automatically after a runtime error. When a module is off, the vanilla code path runs.

## Charts

These charts come from the tests in this repository (details in `docs/BENCHMARKS.md`).
All in-game runs are short 25-second smoke runs on Intel HD 530 graphics, 4 CPU threads,
Java 25, Minecraft 26.4.1, render distance 5. They are not a controlled speed test.

**In-game FPS comparison** (Sodium + FCR, FCR only, no mods):

![In-game FPS comparison](docs/measurements/fcr-comparison.png)

**Chunk preparation speed** (micro benchmarks and measured section compile time):

![Chunk preparation speed](docs/measurements/fcr-chunk-speed.png)

**Chunk preparation speed in plain words for players:**

![Chunk speed for players](docs/measurements/fcr-chunk-speed-gamers.png)

Raw CSV files and charts are in `docs/measurements/`.

## What FCR changes (and why)

Research was done on the local decompiled 26.4.1 renderer (`net/minecraft/client/renderer`).
The measured hot spots and the matching FCR modules are listed in `docs/RESEARCH.md`.

| Module | Config key | What it does | Renderer-safe |
|---|---|---|---|
| Chunk task queue | `optimization.scheduler.queue` | Replaces the linear chunk task scan (O(n) per poll) with a binary heap. Same selection rules: nearest initial compile first, recompile quota, insertion-order ties. | Vanilla pipeline only |
| Upload wait backoff | `optimization.scheduler.spinBackoff` | The upload retry loop spins on `Thread.onSpinWait()`. FCR spins briefly, then parks for a few microseconds (worker threads only). | Vanilla pipeline only |
| Frustum scratch reuse | `optimization.visibility.frustumReuse` | The occlusion graph and particle pass allocated a copied `Frustum` each frame. FCR reuses thread-local scratch frustums with the same math. | Yes |
| Fast visibility graph | `optimization.visibility.visgraphFast` | Resolves the 6x6 face visibility table with a bitmask flood fill on primitive arrays. Verified identical to the vanilla flood fill in tests. | Vanilla pipeline only |
| Array-indexed mesh lookup | `optimization.chunk.meshFastLookup` | Per-layer mesh draws are read from an array and a layer bitmask instead of `EnumMap` lookups. | Vanilla pipeline only |
| Cached layer array | `optimization.chunk.layerArrayCache` | Stops cloning the `ChunkSectionLayer` array for every visible section, every frame. | Vanilla pipeline only |
| Shared block entity snapshot | `optimization.memory.blockEntitySnapshot` | One immutable block entity map copy per chunk per region build, instead of one per section. Bounded cache, cleared every epoch. | Vanilla pipeline only |
| Profiling and benchmark | `optimization.profiling` | Frame time, average FPS, 1% low FPS, heap, GC, compile times and module counters. `/fcr stats`, `/fcr bench start/stop`, CSV files. | Yes |

FCR does not add render pipelines, does not own GPU buffers, does not touch world data, and does
not skip mod callbacks. Custom block models, fluids, block entities, lighting, resource packs and
shader mods go through the same vanilla code paths.

## FCR compared with C2ME

[C2ME (C^2M-Engine)](https://github.com/RelativityMC/C2ME-fabric) is a different kind of mod.
C2ME makes chunk **generation, I/O and loading** faster by using more CPU cores in parallel.
It changes how the world chunk system, world generation and lighting run, and it uses native code
(built with Clang and CMake). It works on the "create and save chunks" side of the game.

FCR works on the **client render** side: the small jobs the client does to prepare a chunk section
for drawing (visibility check, task order, mesh lookup, block entity copies, frustum math).

| | FCR | C2ME |
|---|---|---|
| Main goal | client chunk render preparation | chunk generation, I/O and loading |
| Method | narrow Java changes to hot render paths | multithreading, chunk system and worldgen changes, native code |
| Touches world generation or chunk I/O | No | Yes, with vanilla behavior kept by default |
| Replaces the renderer | No | No |
| Works with Sodium | Turns off renderer modules, keeps frustum reuse and profiling | Not related to rendering |
| Extra CPU threads | No | Yes |
| Tested on this project's machine | Yes: vanilla + FCR, Sodium 0.9.4 + Sodium Extra 0.9.10 + Lithium 0.27.1 + ModMenu 22.0.0-rc.3 + FCR | No |

FCR and C2ME target different bottlenecks (drawing preparation vs chunk generation and loading),
so they can be installed together. FCR was **not** tested together with C2ME here.
C2ME has been developed since 2021 and supports many Minecraft versions. FCR is a new 1.0.0
project for Minecraft 26.4.1 only, and its measured gains are small; no speedup is promised.

## Compatibility

FCR detects the active renderer from the loaded mod list at startup:

- **Vanilla renderer**: all modules can run.
- **Sodium / Embeddium / VulkanMod / BOCC and other terrain renderers**: the renderer owns chunk
  compilation and terrain extraction. FCR disables every module that touches those paths and keeps
  only the renderer-independent modules (`frustumReuse`, `profiling`). This decision is logged.
- **Known optimization mods** (Lithium, ModMenu, Sodium Extra, ImmediatelyFast, EntityCulling,
  ModernFix, FerriteCore, Iris, Reese's Sodium Options and others) are detected and reported. FCR
  has no conflicts with them.
- Unknown renderers are treated like foreign terrain owners when they replace the pipeline.

`/fcr status` prints the detected renderer and the state of every module.

## Configuration

`config/fcr.properties` is created on first start. All keys are documented in the file. Defaults
are conservative for low-resource systems (integrated graphics, 4 cores, 8 GB RAM):

```properties
optimization.scheduler.queue=true
optimization.scheduler.spinBackoff=true
optimization.visibility.frustumReuse=true
optimization.visibility.visgraphFast=true
optimization.chunk.meshFastLookup=true
optimization.chunk.layerArrayCache=true
optimization.memory.blockEntitySnapshot=true
optimization.profiling=true
scheduler.recompileQuota=2
scheduler.rekeyDistanceBlocks=8.0
scheduler.spinParkMicros=50
memory.snapshotCacheSize=16
compatibility.respectOtherRenderers=true
compatibility.safeFallback=true
benchmark.mode=false
benchmark.durationSeconds=30
benchmark.sampleFrames=10
debug.logModuleStates=true
```

Restart the game after changing module switches. Invalid values never break startup; the default
is used instead.

## Commands

- `/fcr status` — detected renderer, module states and reasons, config path.
- `/fcr stats` — live FPS, 1% low, frame times, heap, GC, chunk task and compile counters.
- `/fcr bench start` / `/fcr bench stop` — write a benchmark CSV to `config/fcr/benchmarks/`.
- Set `benchmark.mode=true` to record 30 seconds automatically when you join a world.

## Build and test

Requirements: JDK 25, Gradle 9.9 (Loom 1.20.2 bundled via plugin), internet access for the first
dependency resolution.

```bash
gradle test            # 30 automated tests (queue and visibility equivalence, config, compat, ...)
gradle fcrMicroBench   # pure-Java micro benchmarks -> build/fcr-benchmarks/micro-benchmark.csv
gradle build           # release JAR -> build/libs/fcr-1.0.0.jar
```

Minecraft 26.4.1 ships with official (non-obfuscated) names. The build therefore sets
`fabric.loom.disableObfuscation=true` and uses plain dependencies without a mappings step.

Dev client run with the test mod set (Sodium, Lithium, ModMenu, Sodium Extra in `run/mods`):

```bash
gradle runClient
```

`build.gradle` passes `--quickPlaySingleplayer "New World"` to the dev client. Remove that line if
you want the title screen. Mods placed in `run/mods` are loaded in dev runs.

## Project layout

```
fcr/
├── core/
│   ├── scheduler/      TaskScheduler (heap queue), Backoff
│   ├── chunk/          (renderer hooks live in integration + compatibility/vanilla)
│   ├── visibility/     VisibilityMaskFlood, VisibilityMaskSink
│   ├── memory/         FrameSnapshotCache
│   ├── profiling/      FrameStats, GcStats, Counters, BenchmarkRecorder
│   └── optimization/   OptimizationModule, ModuleState
├── compatibility/
│   ├── vanilla/        VanillaFrustumCache, VanillaCaches, VanillaTaskView
│   ├── sodium/         Sodium policy (SodiumIntegration)
│   ├── renderers/      RendererIntegration, RendererIntegrations
│   ├── detection/      ModLookup, RendererDetector, RendererCapabilities
│   └── fallback/       ModuleRegistry, FcrRuntime
├── integration/
│   ├── fabric/         FcrMod, FcrBridge, FcrCommands, FabricBootstrap
│   └── mixin/          mixins, FcrMixinConfigPlugin, MixinBindings
├── config/             FcrConfig
├── benchmark/          BenchmarkTool + reference implementations
├── tests/              JUnit 6 tests (source dir tests/java)
└── docs/               RESEARCH.md, BENCHMARKS.md, TESTING.md, measurements/
```

The optimization algorithms in `core` are plain Java and tested without the game. Minecraft and
Fabric types appear only in `compatibility/vanilla`, `integration/fabric`, `integration/mixin` and
the thin `compatibility/fallback` runtime.

## Benchmarking

- `gradle fcrMicroBench` compares each algorithm against a reference implementation of the vanilla
  logic on identical input and verifies identical output. Results are written to CSV.
- In-game: enable `benchmark.mode` or use `/fcr bench start`, then stop it. The CSV records frame
  window FPS, 1% low, heap, GC deltas, compile averages and module counters.
- For comparable runs, use the same world, render distance, graphics settings, hardware and warm-up
  time for each configuration (Vanilla, Vanilla + FCR, Sodium, Sodium + FCR).

Measured values from this machine are in [`docs/BENCHMARKS.md`](docs/BENCHMARKS.md). No speedup is
guaranteed: gains depend on the scene, hardware and other mods.

## Documentation

- [`docs/RESEARCH.md`](docs/RESEARCH.md) — renderer research notes and the hot spots found.
- [`docs/BENCHMARKS.md`](docs/BENCHMARKS.md) — micro benchmark and in-game measurement results.
- [`docs/TESTING.md`](docs/TESTING.md) — how the automated tests and the in-game test runs were done.
- [`docs/measurements/`](docs/measurements/) — raw CSV files and the three PNG charts.
- [`tools/IconGen.java`](tools/IconGen.java), [`tools/ChartGen.java`](tools/ChartGen.java),
  [`tools/ChunkChartGen.java`](tools/ChunkChartGen.java) — generators for the icon and the charts.

## License

MIT. FCR contains no Minecraft source code. The decompiled renderer was used for technical
research only.
