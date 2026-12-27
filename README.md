# FCR — Fast Chunk Renderer

FCR is a client-side Fabric performance mod for **Minecraft Java Edition 26.4.1** (Java 25).
It uses narrow Mixins, a native Rust engine for chunk visibility work (with a Java fallback),
and it does not replace the renderer.

Source code: <https://github.com/Ahaduzzamankhan/FCr>

FCR measures first and optimizes second. Every optimization is a separate module with its own
config switch. A module can be disabled by config, by a capability collision with another mod,
or automatically after a runtime error. When a module is off, the vanilla code path runs.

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

## Native Rust engine

The Rust crate in `native/` (`fcr_native`) handles the CPU-heavy, independent chunk visibility
math: it resolves the 36-bit section face visibility table from a 4096-bit opaque map with a
bitmask flood fill. The result is identical to the Java resolver; the benchmark tool and tests
verify equality against the vanilla reference.

- **Boundary:** only primitive buffers (long/int arrays) cross into Rust. No Minecraft Java object
  ever enters native code. Java keeps ownership of the renderer, GPU uploads and all game state.
- **Bridge:** Java 25 Foreign Function & Memory API (`java.lang.foreign`) with downcall handles.
  Single-section calls copy the 512-byte map into a reusable per-thread native buffer; batch calls
  use a short-lived confined arena and copy in/out once.
- **Adaptive worker pool:** persistent bounded worker threads. Small batches (1 section) and the
  Maximum Efficiency profile run inline on the calling thread with no wakeup. Balanced uses about
  half of the CPU threads; Maximum Speed uses all allowed threads. Thread count never exceeds
  `min(profile budget, native.maxThreads, 64)`.
- **Error handling:** every native call is guarded; any failure switches to the Java bitmask
  engine, logs the reason and keeps the game running. `/fcr status`, the GUI and logs show the
  exact reason.
- **Memory ownership:** the engine handle and shared arena are owned by `NativeBindings`; engine
  workers and native scratch are destroyed on world change and disconnect.

Packaged libraries (built by GitHub Actions, one JAR contains all of them):

| Platform | Resource path |
|---|---|
| Windows x86_64 | `native/windows-x86_64/fcr_native.dll` |
| Linux x86_64 | `native/linux-x86_64/libfcr_native.so` |
| Linux ARM64 | `native/linux-aarch64/libfcr_native.so` |
| macOS ARM64 | `native/macos-aarch64/libfcr_native.dylib` |
| macOS x86_64 | `native/macos-x86_64/libfcr_native.dylib` |

At startup FCR detects the OS and CPU architecture, extracts only the matching library from the
JAR to `config/fcr/native/abi1/<platform>/`, loads it and checks the ABI version. Unsupported
platforms or a failed load fall back to the Java engine.

All five libraries in `src/main/resources/native/` are built and unit-tested by the GitHub
Actions workflow `Build native engine` (run 52142795390). The macOS ARM64 library is
cross-compiled with Rust on GitHub's Intel macOS runner, because the ARM64 macOS runner label
stayed in the queue without starting. The `package` job merges all libraries, then runs the mod
tests and JAR build in CI; that job passed.

## In-game GUI

Open **FCR Settings** from the pause menu button or the configurable key (default `F8`).
The screen uses only the vanilla `Screen` API, font, buttons, sliders, checkboxes and tooltips.
`Escape` or **Done** returns to the previous screen.

Pages:

1. **Overview** — engine status, profile, modules active, FPS, heap, GC, process CPU time, chunk queue, compile count.
2. **Performance** — Balanced, Maximum Speed and Maximum Efficiency profiles.
3. **Chunk Engine** — one checkbox per optimization module.
4. **Native Engine** — Rust status, detail, active/max workers, sections processed, native scratch memory, enable switch, thread and batch sliders.
5. **Compatibility** — terrain renderer, active adapters, owned capabilities, adapter errors and any non-active module reasons.
6. **Benchmark** — start/stop CSV recording, auto duration and sample window sliders.
7. **Advanced** — config path, native diagnostics, hook/native counters, fallback options, recompile quota, upload park and snapshot cache sliders.

The engine works without the GUI. Module switches apply after a restart; native worker and
profile settings apply with the Apply button without a restart.

## Performance profiles

| Profile | Behaviour |
|---|---|
| Balanced | Adaptive: half of the CPU threads for native batches, default batch size. |
| Maximum Speed | All allowed native worker threads for batch work. |
| Maximum Efficiency | Native work stays on the calling thread, smaller batches, longer upload park. |

Profiles change CPU use, not results. Chunk selection rules and visibility results stay identical.

## What FCR changes (and why)

Research was done on the local decompiled 26.4.1 renderer (`net/minecraft/client/renderer`).
The measured hot spots and the matching FCR modules are listed in `docs/RESEARCH.md`.

| Module | Config key | What it does | Capabilities it needs |
|---|---|---|---|
| Chunk task queue | `optimization.scheduler.queue` | Binary heap queue with the vanilla selection rules, identity task deduplication, stale-task pruning and queue-wait timing. | terrain compilation, task scheduling |
| Upload wait backoff | `optimization.scheduler.spinBackoff` | Short spin then bounded park in the upload retry loop (worker threads only). | terrain compilation |
| Frustum scratch reuse | `optimization.visibility.frustumReuse` | Reuses thread-local offset frustums with the same math. | frustum allocation |
| Fast visibility graph | `optimization.visibility.visgraphFast` | Native Rust bitmask flood fill when loaded, Java bitmask fallback otherwise; verified equal to vanilla. | terrain compilation, visibility computation |
| Array-indexed mesh lookup | `optimization.chunk.meshFastLookup` | Array + layer bitmask instead of `EnumMap` lookups. | terrain compilation |
| Cached layer array | `optimization.chunk.layerArrayCache` | Stops cloning the layer enum array per visible section per frame. | terrain compilation, terrain extraction |
| Shared block entity snapshot | `optimization.memory.blockEntitySnapshot` | One immutable map copy per chunk per region build, bounded cache cleared every epoch. | terrain compilation, section copy |
| Profiling and benchmark | `optimization.profiling` | Frame time, FPS, 1% low, heap, GC, compile time, preparation and queue latency percentiles, CPU time, native memory, module counters, CSV export. | none |

FCR does not add render pipelines, does not own GPU buffers, does not touch world data and does
not skip mod callbacks. FCR never moves Minecraft objects into Rust, and the renderer keeps doing
all GPU uploads and final drawing.

## Compatibility (capability adapters)

Each renderer or performance mod has an independent adapter that only declares **capabilities**
it owns. FCR decides per module whether one of the module's needed capabilities is owned by a
foreign adapter. An adapter probe failure is recorded on its own and cannot disable another
adapter or unrelated FCR modules.

| Mod | Capabilities | Effect on FCR |
|---|---|---|
| Vanilla renderer | none | all modules enabled |
| Sodium / Embeddium | terrain compilation, task scheduling, terrain extraction, visibility, section copy | terrain-pipeline modules skipped, frustum reuse and profiling stay active |
| Iris | shader pipeline | none (FCR adds no pipeline); all modules enabled |
| C2ME | worldgen scheduling | none; works on chunk generation/IO, not rendering |
| ImmediatelyFast | immediate buffering | none |
| Lithium | none | none |
| VulkanMod, BOCC, OptiFabrick, Canvas, other terrain owners | full terrain set | terrain-pipeline modules skipped, frustum reuse and profiling stay active |

`/fcr status` prints the renderer, active adapters, owned capabilities, adapter errors and the
state of every module. `compatibility.respectOtherRenderers=false` turns the capability gating off.

## FCR compared with C2ME

[C2ME (C^2M-Engine)](https://github.com/RelativityMC/C2ME-fabric) makes chunk **generation, I/O
and loading** faster with multithreading, chunk system/worldgen changes and native code (Clang +
CMake). FCR works on the **client render preparation** side and now also uses a small native
Rust library for visibility math.

| | FCR | C2ME |
|---|---|---|
| Main goal | client chunk render preparation | chunk generation, I/O and loading |
| Native code | optional Rust visibility engine (Java fallback) | required native modules |
| Touches world generation or chunk I/O | No | Yes, vanilla behavior kept by default |
| Replaces the renderer | No | No |
| Works with Sodium | Skips terrain modules, keeps frustum reuse and profiling | Not related to rendering |
| Extra CPU threads | Yes, only for native visibility batches (off in Maximum Efficiency, caller only for single sections) | Yes, for worldgen and chunk IO |
| Tested on this project's machine | Unit tests + earlier smoke runs (before native/GUI changes) | No |

Both target different bottlenecks and can be installed together. FCR was **not** tested together
with C2ME. No speedup is promised.

## Configuration

`config/fcr.properties` is created on first start. All keys are documented in the file. Invalid
values never break startup; defaults are used instead.

```properties
profile=balanced
optimization.scheduler.queue=true
optimization.scheduler.spinBackoff=true
optimization.visibility.frustumReuse=true
optimization.visibility.visgraphFast=true
optimization.chunk.meshFastLookup=true
optimization.chunk.layerArrayCache=true
optimization.memory.blockEntitySnapshot=true
optimization.profiling=true
native.enabled=true
native.maxThreads=0
native.batchSize=16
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

Restart the game after changing module switches. Native settings can be applied from the GUI.

## Commands and keybind

- `/fcr status` — renderer, adapters, capabilities, adapter errors, native status, module states and reasons.
- `/fcr stats` — frame stats, heap, GC, chunk tasks, compiles, visibility, native/fallback counts.
- `/fcr gui` — open FCR Settings.
- `/fcr bench start` / `/fcr bench stop` — write a benchmark CSV to `config/fcr/benchmarks/`.
- `F8` (configurable in Controls → FCR) — open FCR Settings when no screen is open.
- Pause menu → **FCR Settings...** button.

## Benchmarking

- `gradle fcrMicroBench` compares each algorithm against a reference implementation on identical
  input and verifies identical output; results go to `build/fcr-benchmarks/micro-benchmark.csv`.
- In-game CSV (`/fcr bench start|stop`, GUI Benchmark page or `benchmark.mode=true`) records:
  frame/FPS, heap, GC, tasks, compiles, visibility, snapshots, frustum reuse, spin parks,
  and the extended columns: `prep_p50_ms`, `prep_p95_ms`, `prep_p99_ms`, `prep_throughput_per_s`,
  `cpu_percent`, `cpu_ms_per_chunk`, `queue_p50_ms`, `queue_p95_ms`, `native_memory_mb`,
  `gpu_upload_ms`.
- `gpu_upload_ms` is written as `-1` (not measured separately): FCR has no GPU timer query and
  does not own uploads; the renderer's upload time cannot be split from the compile task without
  driver queries. Frame time and compile time are measured.
- Compare Vanilla, FCR, Sodium, Sodium + FCR and compatible mod combinations under identical
  world, render distance, settings, hardware and warm-up.

Measured values from earlier runs are in [`docs/BENCHMARKS.md`](docs/BENCHMARKS.md). They predate
the native engine and GUI; new in-game runs are needed to measure those. No speedup is guaranteed.

## Build and test

Requirements: JDK 25, Gradle 9.9 (Loom 1.20.2 bundled), Rust 1.8x+ with Cargo, internet access
for the first dependency resolution.

```bash
gradle test                  # 42 automated tests (core, config, adapters, benchmark CSV, native bridge/fallback)
gradle fcrMicroBench         # pure-Java micro benchmarks -> build/fcr-benchmarks/micro-benchmark.csv
gradle fcrNativeTest         # Rust unit tests (cargo test --release)
gradle fcrNativeHost         # build host library and copy it into src/main/resources/native
gradle build                 # release JAR -> build/libs/fcr-1.0.0.jar (includes resources/native/**)
```

Minecraft 26.4.1 ships with official (non-obfuscated) names; the build sets
`fabric.loom.disableObfuscation=true`.

Native libraries for all five targets are built and unit-tested by
`.github/workflows/native-build.yml` (Windows x86_64, Linux x86_64, Linux ARM64, macOS ARM64,
macOS x86_64). Each job uploads its library; the `package` job merges them into
`src/main/resources/native/` and runs the mod build and tests with all libraries present.

Dev client run with the test mod set (Sodium, Lithium, ModMenu, Sodium Extra in `run/mods`):

```bash
gradle runClient
```

`build.gradle` passes `--quickPlaySingleplayer "New World"` to the dev client. Remove that line if
you want the title screen. Mods placed in `run/mods` are loaded in dev runs.

## Test status (honest notes)

- Automated Java tests and Rust unit tests pass locally on Windows x86_64; the Windows library
  was loaded through the real FFM bridge and matched the Java result on random and structured
  patterns. Other platform libraries are compiled and unit-tested on GitHub runners, not run on
  this machine.
- The native engine, capability adapters and GUI were **not** run in the game yet. In-game
  behaviour, mixin application for the pause-menu button and the keybind still need an in-game test.
- `gpu_upload_ms` is not measured (-1). VRAM use is unchanged by design (no new GPU resources).
- Earlier smoke runs (Sodium + FCR, vanilla + FCR, baseline) are kept in `docs/measurements/`.

## Project layout

```
native/                  Rust crate (fcr_native): visibility flood fill + adaptive worker pool
src/main/java/dev/fcr/
├── core/                scheduler, visibility, memory, profiling (LatencyWindow, CpuSampler), optimization
├── compatibility/       detection, renderers (capability adapters), vanilla, nativebridge, fallback
├── nativeengine/        FFM bindings (Java 25 java.lang.foreign) + platform library loader
├── config/              FcrConfig, PerformanceProfile
├── integration/fabric/  FcrMod, FcrBridge, FcrCommands, gui/FcrConfigScreen
├── integration/mixin/   gated mixins (plugin, bindings, hooks)
├── benchmark/           BenchmarkTool + reference implementations
src/main/resources/native/<platform>/   packaged native libraries
tests/java/              JUnit 6 tests
docs/                    RESEARCH.md, BENCHMARKS.md, TESTING.md, measurements/
.github/workflows/       native-build.yml (5-target build + package + mod build)
```

## Documentation

- [`docs/RESEARCH.md`](docs/RESEARCH.md) — renderer research notes.
- [`docs/BENCHMARKS.md`](docs/BENCHMARKS.md) — measurement results and limitations.
- [`docs/TESTING.md`](docs/TESTING.md) — how tests and in-game runs were done.
- [`docs/measurements/`](docs/measurements/) — raw CSV files and PNG charts.
- [`tools/`](tools/) — icon and chart generators.

## License

MIT. FCR contains no Minecraft source code. The decompiled renderer was used for technical
research only.
