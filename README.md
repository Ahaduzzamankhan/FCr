# FCR — Fast Chunk Renderer

FCR is a client-side Fabric rendering engine for **Minecraft Java Edition 26.4.1** (Java 25).
It is a Rust-first terrain rendering engine: the Rust crate owns the chunk scheduler, section
mesher, visibility/frustum culling, mesh storage and GPU terrain renderer state, while Java is a
minimal Minecraft/Fabric bridge and RenderPearl call executor. FCR can act as the **primary
renderer** through explicit renderer integrations.

Source code: <https://github.com/Ahaduzzamankhan/FCr>

FCR measures first and optimizes second. Every optimization is a separate module with its own
config switch. A module can be disabled by config, by a capability collision with another mod,
or automatically after a runtime error. When a module is off, the vanilla code path runs.

## Primary renderer ownership

The in-game setting **Use FCr as Primary Renderer: ON / OFF** is in the Compatibility page of the
FCR Settings GUI. It is **OFF by default** and is saved as `renderer.primary` in
`config/fcr.properties`. Changing it always requires a Minecraft restart; the running session
never switches renderer ownership. The toggle controls actual renderer ownership, not just
optimization calculations.

When it is **OFF**:

- FCR does not take ownership. The renderer that was selected before (vanilla, Sodium,
  Embeddium, VulkanMod and so on) keeps its rendering responsibilities.
- FCR skips only the modules whose capability is owned by another renderer, and keeps
  renderer-independent modules (frustum scratch reuse, profiling) active.

When it is **ON**:

- FCR verifies its own readiness first: every module that implements an FCR-owned capability
  must be enabled, and the ABI 3 native Rust renderer must be loaded. If one is disabled by
  config or the native renderer is missing, FCR does not take ownership.
- For every competing renderer that owns a required capability, FCR needs a verified takeover
  report. Ownership is all-or-nothing: no partial takeover.
- If all checks pass, FCR owns these capabilities: terrain compilation, chunk task scheduling,
  terrain extraction, visibility computation, section copy and frustum allocation. Its mixins
  drive the vanilla chunk pipeline (`SectionRenderDispatcher`, `SectionOcclusionGraph`,
  `VisGraph`, `CompiledSectionMesh`, `SectionCopy`, frustum reuse) with FCr scheduling,
  visibility, section processing, mesh lookup and frame lifecycle hooks.
- If any check fails, FCR automatically falls back: the previous renderer keeps ownership, FCR
  reports the exact reason in the GUI, `/fcr status` and the log, and it does not claim a
  takeover.

### Implemented renderer integrations

| Renderer | Takeover when toggle ON | How |
|---|---|---|
| Vanilla | Yes | FCR mixins own the vanilla chunk pipeline directly; no competing hooks exist. |
| Sodium / Embeddium | Yes, after restart | FCR writes a tiny generated companion mod (`mods/fcr-primary-renderer-<hash>.jar`) that uses Sodium's documented `sodium:options` inter-mod key (and `embeddium:options`) to disable only the overlapping terrain groups: `mixin.core`, `mixin.features.render.world`, `mixin.features.render.entity`, and the dependent vertex-writer groups `mixin.features.render.immediate`, `mixin.features.render.particle` and `mixin.features.render.gui`. Non-conflicting Sodium features (options GUI, debug hooks, texture animations, workarounds, world mixins) stay enabled. While FCR is primary, a small compatibility mixin restores Sodium's `ExtendedTextureAtlas` hook on the vanilla block/item atlases so Sodium's Fabric Renderer API path (moving blocks, non-terrain models) keeps working. The companion mod is removed when the toggle is OFF. |
| Iris | No takeover | Iris needs Sodium's terrain renderer for its shader pipeline. If Iris is loaded, FCR keeps Sodium in control so shaders keep working. |
| VulkanMod, Canvas, BOCC, OptiFabrick, other terrain owners | No takeover | These renderers have no safe runtime takeover API. FCR detects them, reports the takeover as unsupported and keeps them in control. |
| C2ME | Not touched | C2ME keeps chunk generation, loading and I/O scheduling. |
| Lithium | Not touched | No rendering capability overlap. |
| ImmediatelyFast | Not touched | Immediate-mode buffering is never taken over; the capability stays with ImmediatelyFast. |

The companion file name and mod id include a short hash of the option set. An updated option
set writes a new file instead of replacing a file that Windows may still hold open, and stale
companion files are deleted or marked for delete on exit.

The Sodium-family takeover is verified in the running session: the companion mod must be
loaded and Sodium's own mixin config must report the terrain renderer mixins as disabled. If the
verification fails, FCR falls back instead of claiming ownership. The companion jar is generated
only when the toggle is ON and is deleted when the toggle is OFF. FCR never edits another mod's
configuration file. A `mods` folder that is not writable causes a reported fallback.

Limits of the takeover: it changes Sodium-family chunk rendering only. Shader pipelines are not
implemented by FCR, so Iris sessions stay with Sodium. FCR uses Minecraft's vanilla graphics
objects for terrain buffers and drawing; it does not replace the GPU allocator or shader
pipeline. The GUI and `/fcr status` show the requested toggle, the active renderer, the previous
renderer, FCr ownership state, the owner of every capability, takeover notes and any restart
requirement.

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

The Rust crate in `native/` (`fcr_native`, ABI 3) is the primary terrain rendering engine. It is
split into clear modules: `scheduler`, `chunk`, `section`, `visibility`, `frustum`, `mesh`,
`memory`, `gpu`, `shaders`, `render_pass`, `renderer`, `frame` and `worker`.

Rust owns:

- **Chunk engine:** task priority queues, deduplication, recompile quota, camera re-keying
  (`scheduler`); section model/fluid template registry and model ids (`chunk`/`mesh`); section
  meshing in `mesh.rs` — face culling, ambient occlusion, smooth lighting, tint, vertex/index
  record generation, baked-quad deduplication, Minecraft 26.4.1 terrain buffer packing; section
  face visibility masks (`visibility`); frustum AABB tests (`frustum`); mesh metadata and storage
  (`section`); CPU-side mesh memory accounting (`memory`); worker pool sizing (`worker`).
- **GPU renderer:** GPU resource IDs and create/destroy/upload command lifecycle (`gpu`);
  pipeline/layer selection (`shaders`); per-frame draw list construction, layer filtering,
  frustum culling, translucent back-to-front sorting and draw submission records
  (`renderer`/`render_pass`); frame camera/frame lifecycle (`frame`).

Java is only the Minecraft/Fabric bridge: mod lifecycle, Mixins, Minecraft object access,
section/light/tint/model-template extraction into primitive buffers, Java 25 FFM bindings,
configuration/GUI, compatibility adapters, ownership decisions and the thin RenderPearl call
executor. No mesh vertices, indices or terrain draw decisions are generated in Java in primary
mode.

- **FFM boundary:** only primitive buffers, opaque handles and primitive result structs cross into
  Rust. No Minecraft Java object ever enters native code. The ABI is versioned; ABI 3 adds the
  chunk engine and renderer exports. ABI 1/2 libraries still load for visibility/math only, but
  primary takeover is refused when the ABI 3 renderer is missing.
- **RenderPearl limitation:** Minecraft 26.4.1 graphics objects (`RenderPass`, `GpuBuffer`,
  texture views, compiled pipelines) are Java objects owned by the game/render thread and cannot
  cross FFM. Java executes the RenderPearl calls (buffer create/close, uniform bind, pipeline
  bind, `drawIndexed`) on the render thread, but Rust decides which resources exist, which
  pipeline/layer is used, which sections are drawn and in what order. Rust also owns every vertex
  byte; Java copies those bytes once into the GPU buffer that Rust requested. The terrain shader
  program itself stays Minecraft's compiled RenderPearl terrain pipeline so resource-pack shader
  variants and Minecraft's graphics state remain valid; Rust owns the layer pipeline selection
  and the exact terrain vertex format.
- **Primary ownership:** when "Use FCr as Primary Renderer" is ON, FCR requires a loaded ABI 3
  native renderer in addition to verified takeover reports and enabled required modules. If any
  check fails, ownership falls back cleanly to the previous renderer and Java-only mixins are not
  applied. In primary mode vanilla `SectionCompiler` meshing and vanilla terrain draw submission
  are cancelled; `FcrSectionMesh` replaces the section mesh and the Rust renderer draws all
  layers. There is no duplicate terrain rendering path.
- **Lifecycle:** compile workers attach new meshes and queue GPU create/destroy commands; the
  render thread drains those commands in the frame hook before drawing. World change/disconnect
  calls renderer shutdown, drains destroy commands, closes all GPU buffers, clears template
  caches and recreates the native engine. Native buffers are only read during the single upload
  copy and are freed when the mesh handle closes.
- **Fallback outside primary mode:** visibility/frustum/scheduler paths fall back to their
  existing Java implementations only when FCR is not the primary renderer (or the native
  library is unavailable before ownership). In primary mode there is no Java terrain mesher or
  Java renderer fallback.

Packaged libraries (built by GitHub Actions, one JAR contains all of them):

| Platform | Resource path |
|---|---|
| Windows x86_64 | `native/windows-x86_64/fcr_native.dll` |
| Linux x86_64 | `native/linux-x86_64/libfcr_native.so` |
| Linux ARM64 | `native/linux-aarch64/libfcr_native.so` |
| macOS ARM64 | `native/macos-aarch64/libfcr_native.dylib` |
| macOS x86_64 | `native/macos-x86_64/libfcr_native.dylib` |

At startup FCR detects the OS and CPU architecture, extracts only the matching library from the
JAR, loads it and checks the ABI version. Unsupported platforms or a failed ABI 3 load keep the
previous renderer in control. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the full
module and ownership map.

## In-game GUI

Open **FCR Settings** from the pause menu button or the configurable key (default `F8`).
The screen uses only the vanilla `Screen` API, font, buttons, sliders, checkboxes and tooltips.
`Escape` or **Done** returns to the previous screen.

Pages:

1. **Overview** — engine status, profile, modules active, FPS, heap, GC, process CPU time, chunk queue, compile count.
2. **Performance** — Balanced, Maximum Speed and Maximum Efficiency profiles.
3. **Chunk Engine** — one checkbox per optimization module.
4. **Native Engine** — Rust status, detail, active/max workers, sections processed, native scratch memory, enable switch, thread and batch sliders.
5. **Compatibility** — **Use FCr as Primary Renderer: ON/OFF** toggle, active and previous renderer, FCr ownership state, restart requirement, owned capabilities, takeover notes, adapters, mods, adapter errors and any non-active module reasons.
6. **Benchmark** — start/stop CSV recording, auto duration and sample window sliders.
7. **Advanced** — config path, native diagnostics, hook/native counters, fallback options, recompile quota, upload park and snapshot cache sliders.

The engine works without the GUI. Module switches and the primary renderer toggle apply after a
restart; native worker and profile settings apply with the Apply button without a restart.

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
| Fast visibility graph | `optimization.visibility.visgraphFast` | Native Rust bitmask flood fill when loaded, Java bitmask fallback outside primary mode; verified equal to vanilla. | terrain compilation, visibility computation |
| Array-indexed mesh lookup | `optimization.chunk.meshFastLookup` | Array + layer bitmask instead of `EnumMap` lookups. | terrain compilation |
| Cached layer array | `optimization.chunk.layerArrayCache` | Stops cloning the layer enum array per visible section per frame. | terrain compilation, terrain extraction |
| Shared block entity snapshot | `optimization.memory.blockEntitySnapshot` | One immutable map copy per chunk per region build, bounded cache cleared every epoch. | terrain compilation, section copy |
| Profiling and benchmark | `optimization.profiling` | Frame time, FPS, 1% low, heap, GC, compile time, preparation and queue latency percentiles, CPU time, native memory, module counters, CSV export. | none |

FCR does not add a shader pipeline, does not own GPU buffers, does not touch world data and does
not skip mod callbacks. FCR never moves Minecraft objects into Rust. When FCr is the primary
renderer, it owns chunk visibility, preparation, scheduling, section processing, mesh metadata
lookup and frustum scratch handling; Minecraft's renderer still performs the final GPU uploads
and draw calls for the buffers FCr prepares. When the toggle is OFF, the selected renderer keeps
all of its responsibilities.

## Compatibility (capability adapters)

Each renderer or performance mod has an independent adapter that only declares **capabilities**
it owns. FCR decides per module whether one of the module's needed capabilities is owned by a
foreign adapter. An adapter probe failure is recorded on its own and cannot disable another
adapter or unrelated FCR modules.

| Mod | Capabilities | Effect on FCR when toggle is OFF |
|---|---|---|
| Vanilla renderer | none | all modules enabled |
| Sodium / Embeddium | terrain compilation, task scheduling, terrain extraction, visibility, section copy | terrain-pipeline modules skipped, frustum reuse and profiling stay active |
| Iris | shader pipeline | none (FCR adds no pipeline); all modules enabled (kept OFF takeover for shaders) |
| C2ME | worldgen scheduling | none; works on chunk generation/IO, not rendering |
| ImmediatelyFast | immediate buffering | none |
| Lithium | none | none |
| VulkanMod, BOCC, OptiFabrick, Canvas, other terrain owners | full terrain set | terrain-pipeline modules skipped, frustum reuse and profiling stay active |

When the primary renderer toggle is ON, capability conflicts with a competing terrain renderer
are cleared only if that renderer's takeover report is verified (`APPLIED` or `NOT_NEEDED`).
Non-rendering capabilities (Iris shader pipeline, C2ME worldgen, ImmediatelyFast immediate
buffering) are never taken over. `/fcr status` prints the toggle, active renderer, FCr ownership,
capability owners, takeover notes, restart requirement, adapters, adapter errors and every module
state. `compatibility.respectOtherRenderers=false` turns the capability gating off for the
already-disabled path only; it never makes FCr claim ownership.

## FCR compared with C2ME

[C2ME (C^2M-Engine)](https://github.com/RelativityMC/C2ME-fabric) makes chunk **generation, I/O
and loading** faster with multithreading, chunk system/worldgen changes and native code (Clang +
CMake). FCR works on the **client render preparation** side and now also uses a small native
Rust library for visibility math.

| | FCR | C2ME |
|---|---|---|
| Main goal | client chunk render preparation | chunk generation, I/O and loading |
| Native code | Rust-first terrain engine (ABI 3) | required native modules |
| Touches world generation or chunk I/O | No | Yes, vanilla behavior kept by default |
| Replaces the renderer | Yes when the primary renderer toggle is ON and takeover is verified; OFF by default | No |
| Works with Sodium | OFF: skips terrain modules, keeps frustum reuse and profiling. ON: bypasses overlapping Sodium mixins through the `sodium:options` companion override and owns the terrain pipeline | Not related to rendering |
| Extra CPU threads | Yes, only for native visibility batches (off in Maximum Efficiency, caller only for single sections) | Yes, for worldgen and chunk IO |
| Tested on this project's machine | Unit tests + earlier smoke runs (before native/GUI changes) | No |

Both target different bottlenecks and can be installed together. FCR was **not** tested together
with C2ME. No speedup is promised.

## Configuration

`config/fcr.properties` is created on first start. All keys are documented in the file. Invalid
values never break startup; defaults are used instead.

```properties
renderer.primary=false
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

Restart the game after changing module switches or `renderer.primary`. Native settings can be
applied from the GUI.

## Commands and keybind

- `/fcr status` — primary renderer toggle, active renderer, FCr ownership, capability owners, takeover notes, restart requirement, adapters, adapter errors, native status, module states and reasons.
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
gradle test                  # automated tests (core, config, adapters, ownership/takeover, override JAR, benchmark CSV, native bridge/fallback)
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
- The ownership planner, config persistence, override JAR generation and module gating are
  covered by offline unit tests. The primary renderer toggle, Sodium-family takeover, GUI
  toggle, capability report and frame ownership hook were **not** run in the game. In-game
  testing is manual and left to the user.
- `gpu_upload_ms` is not measured (-1). Primary mode uses one vertex buffer per non-empty section layer, created from Rust-owned mesh bytes and closed by the Rust resource lifecycle.
- Earlier smoke runs (Sodium + FCR, vanilla + FCR, baseline) are kept in `docs/measurements/`
  and predate the primary-renderer toggle.

## Known limitations

- Iris shader packs are not supported in FCr primary mode. With Iris loaded, FCr keeps Sodium in
  control and falls back automatically.
- VulkanMod, Canvas, BOCC, OptiFabrick and OptiFine have no safe runtime takeover API, so FCr
  detects them and falls back to them automatically.
- Embeddium support uses the same Sodium-family override mechanism. Embeddium versions that do
  not read `embeddium:options` (or `sodium:options`) are treated as not taken over.
- Sodium's entity culling, sky/cloud and vertex-writer fast paths depend on its core terrain
  hooks, so they are disabled during takeover together with the terrain renderer. They are not
  reimplemented by FCr; unrelated mods such as ImmediatelyFast keep their own immediate-mode
  buffering.
- Primary-mode meshing limitations: block model templates are resolved per block state with a
  fixed random seed (position-seeded random model variants are not selected per block), face
  culling uses solid-neighbour culling rather than every `Block.shouldRenderFace` model-shape
  rule, fluid meshing uses each fluid cell's own height and still texture (no flow-height
  averaging, flowing texture or fluid overlay pass), and section upload fade is fixed at full
  visibility. These are Rust implementation gaps to refine in follow-up work; the architecture
  and ownership are complete.
- The primary renderer toggle requires a restart. A stale companion override is removed at the
  next start; if it was loaded for the previous session, one additional restart is required to
  restore the previous renderer.
- GPU buffer allocation, shaders and final draw submission stay with Minecraft's renderer classes;
  FCr owns chunk scheduling, visibility, section processing, mesh metadata, frustum scratch reuse
  and renderer lifecycle integration.

## Project layout

```
native/                  Rust crate (fcr_native): visibility flood fill + adaptive worker pool
src/main/java/dev/fcr/
├── core/                scheduler, visibility, memory, profiling (LatencyWindow, CpuSampler), optimization
├── compatibility/       detection, renderers (capability adapters), ownership (decision + override JAR), vanilla, nativebridge, fallback
├── nativeengine/        FFM bindings (Java 25 java.lang.foreign) + platform library loader
├── config/              FcrConfig, PerformanceProfile
├── integration/fabric/  FcrMod, FcrBridge, FcrCommands, FabricRendererTakeover, FcrRendererControl, gui/FcrConfigScreen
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
