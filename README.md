<div align="center">
  <img src="src/main/resources/assets/fcr/icon.png" alt="FCR icon" width="96" height="96">
  <h1>FCR — Fast Chunk Renderer</h1>
  <p>A small Fabric mod that takes some of the CPU load off chunk preparation — and runs full native chunk generation in Rust on Minecraft 26.1–26.4.1 — while Sodium handles rendering.</p>

  <p>
    <img alt="Supported on Fabric" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/supported/fabric_vector.svg">
    <img alt="Requires Fabric API" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/requires/fabric-api_vector.svg">
    <a href="docs/index.html"><img alt="Documentation on GitHub Pages" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/documentation/ghpages_vector.svg"></a>
    <a href="https://github.com/Ahaduzzamankhan/FCr"><img alt="Available on GitHub" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/available/github_vector.svg"></a>
    <img alt="Built with Java" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/built-with/java_vector.svg">
    <img alt="Built with Gradle" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/built-with/gradle_vector.svg">
  </p>

  <p>
    <a href="docs/index.html">Docs</a> ·
    <a href="https://github.com/Ahaduzzamankhan/FCr/issues">Report an issue</a> ·
    <a href="LICENSE">Apache-2.0 License</a>
  </p>
</div>

FCR sits alongside **Sodium** for Minecraft **26.1, 26.1.2, 26.2, 26.3, 26.4 and 26.4.1**. Sodium stays in charge of the GPU pipeline, shaders, and rendering; FCR focuses on the CPU-heavy chunk prep work underneath it (plus full native chunk generation on **every supported version**), using a bundled Rust library (FFM, **ABI 6**, Worldgen ABI 1) with an automatic Java fallback if anything native fails to load or encounters an unsupported worldgen node.

It's built with laptops and lower-core CPUs in mind, where keeping chunk builds from starving the render thread or integrated server matters more than chasing synthetic peak FPS.

## What it does

- **Rust occlusion BFS** — packs 4,096-cell opaque bitsets and solves face-visibility masks in a Rust batch call through Java's Foreign Function & Memory API.
- **Native noise biomes (all versions)** — runs `createNoiseBiomes` (Stage 3) in Rust with the six climate router roots and a vanilla-equivalent climate R-tree lookup.
- **Native biome upscaling (all versions)** — runs `createBiomes` (Stage 4: 4×4×4 → 16×16×16) in Rust via `NativeBiomeResolver`, with a single-biome chunk fast path, lazy fiddle computation, and `ThreadLocal` / `thread_local!` scratch buffers on both Java and Rust sides to avoid per-chunk allocations.
- **Full native chunk generation (all versions)** — compiles the density router, nested cubic splines, upscaling, blended noise, aquifers, carving mask, surface rules and extensions, clay bands, ore veins, weird-scaled sampling and the structure beardifier into a native plan. On 26.3+ this uses the concrete `densityfunction/generator|op` classes directly; on 26.1–26.2 a reflection-based legacy emitter (`LegacyTerrainPlanCompiler`) maps the older `DensityFunctions$*` records and `SurfaceRules$*` sources onto the same Rust plan format. Rust builds the chunk and Java writes sections, post-processing bits and all four heightmaps. Unsupported or custom worldgen falls back cleanly to vanilla.
- **CPU-aware worker pacing** — caps background chunk worker counts while reserving 2 cores (clamped `1..=8`) so the render thread and integrated server mob AI stay responsive.
- **Redstone rebuild folding** — tracks rapid dirty-section bursts from clocks, observers, and pistons and folds duplicate rebuilds without dropping the final update.
- **Translucent sorting helpers** — works alongside Sodium's sorter for water, glass, and ice layers.
- **Zero-crash fallback** — if the native library isn't available, doesn't match the expected ABI, or hits an unsupported custom/vanilla worldgen node, FCR drops back to Java automatically and the game keeps running.

## Current worldgen coverage (26.1–26.4.1)

| Stage / Feature | Status | Notes |
|---|---|---|
| `createBiomes` (Stage 4) | **Live in Rust** | Falls back to vanilla `CachedChunkBiomeResolver` on any error |
| `buildTerrain` / `fillFromNoise` (Stage 5) | **Live in Rust (full pipeline)** | Density, aquifers, carving, surface rules/extensions, clay bands, ore veins, heightmaps; clean vanilla fallback on unsupported plans or non-empty `Blender` |
| `createNoiseBiomes` (Stage 3) | **Live in Rust** | Falls back to vanilla on errors, non-multi-noise sources, non-empty blender or upgrade chunks |
| Weird-scaled sampling, structure beardifier, legacy ore veins | **Live in Rust** | Rust ops 23/24 and surface op 17; beardier grid is computed in Java from the vanilla `Beardifier` and passed via `build_chunk_v3` (falls back to v2/zero when unavailable) |
| `DomainWarpFunction` | **Experimental (opt-in)** | Controlled by **Custom Datapack Worldgen (Experimental)** in FCR settings; off keeps vanilla fallback |

Results closely match vanilla for supported routers (same seed produces the same overall terrain layout), though minor visual/block differences still exist in steep cliffs, vegetation/trees, and ore/feature placement during active alpha testing. Turn on **Custom Datapack Worldgen (Experimental)** to compile custom datapack worldgen, including `domain_warp` nodes, on the native path. Unsupported or modded custom nodes and retrogen/blending still stay on Minecraft's normal worldgen path.

### Measured visual parity (alpha test)

Color-coded pixel-diff test comparing FCR (density cell mode `8`, clouds off) against vanilla on the same seed and coordinates (`1512×795`):

| Color | Meaning | Non-sky share |
|---|---|---:|
| Green | Nearly identical | **28.2%** |
| Yellow | Close match | **37.0%** |
| Red | Mismatched | **34.8%** |
| Blue | Sky & clouds | Excluded |

Combined **green + yellow = 65.2%** matching or close across non-sky pixels. In the earlier binary threshold diff (`1512×795`), the full frame measured **81.81% matching** (**72.97%** below the horizon, `y=261..795`).

> Remaining red zones are concentrated on steep cliff bands (right), ridge/tree silhouettes (left), and minor ore/feature placement (e.g., coal ore). Because these are screen-space pixel diffs (not block-by-block chunk diffs), lighting, grass/flowers, foliage, and a small estimated camera offset between captures (~0.5–0.8 blocks forward, ~0.5 blocks down, <0.1 blocks laterally, ~1–1.5° yaw left, ~1.3° pitch up) inflate the yellow/red percentages.

See [`native/chunk/IMPLEMENTATION.md`](native/chunk/IMPLEMENTATION.md) for the exact per-module status and roadmap.

## Installation

1. Install **Fabric Loader 0.20.1** and **Fabric API** for Minecraft **26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4 or 26.4.1**.
2. Install **Sodium 0.8.0+** matching your Minecraft version.
3. Put the matching FCR game jar (`fcr-0.1.5+<version>.jar`, for example `fcr-0.1.5+26.4.x.jar` or `fcr-0.1.5+26.1.x.jar`) into your `mods` folder. Do **not** install the `-sources.jar` file.
4. Launch the game. FCR turns itself on with sensible defaults.

## Compatibility

**FCR and C2ME cannot be installed together.** Fabric Loader will stop startup and report the conflict if either `c2me-fabric` or `c2me` is present. Choose one chunk-generation mod; remove one before launching.

## Settings & debug

Open **Video Settings → Sodium Options → FCR**. The settings page uses Sodium's own layout and search bar, with toggles for Rust Occlusion BFS, Worker Pacing, performance profile, native worker limit, and batch size.

Most toggles apply **without a restart** (their handlers check live module state, and the registry is refreshed on save). The exceptions — marked in-game — are the Sodium render hooks and native engine sizing, whose mixins/engine are created once at startup:

| Setting | Applies |
|---|---|
| Native Terrain Generation, CSP Density Pruning, Custom Datapack Worldgen (Experimental), FACP Scheduling, Performance Profile, Profiling, Block Entity Snapshot, Chunk Loading Mode (Classic/View-Ahead/Surrounded, +distance/budget), Aquifer Fluids, Isolated Generation | Immediately |
| Rust Occlusion BFS, Worker Pacing, Redstone Coalescing, Translucent Sorting | Restart |
| Use Rust Native Engine, Native Worker Limit, Native Batch Size, Generation In-Flight Cap (next world load) | Restart |

Press **F3** in-game to see live FCR stats (batch per frame, prep time, folded redstone marks, active workers), or use the chat commands:

| Command | Description |
|---|---|
| `/fcr status` | Active engine, modules, and current worker budget |
| `/fcr stats` | FPS, compile counts, visibility, and pacing stats |
| `/fcr bench start` / `/fcr bench stop` | Starts or stops a CSV benchmark capture |

## Performance profiles

- **Balanced** — default for most machines; reserves cores for rendering, mob AI, and singleplayer.
- **Maximum Speed** — lets allowed threads push chunk prep as fast as possible.
- **Maximum Efficiency** — limits chunk building to 1 worker thread to keep CPU usage and battery draw low (new chunks will appear slower).

> Note: On all supported Minecraft versions, FCR runs native `createNoiseBiomes`, `createBiomes` and full chunk generation, with clean vanilla fallback for custom or unsupported worldgen. Sodium integration hooks activate only when the installed Sodium 0.8.0+ build has the required classes and methods.

## Building from source

You'll need **JDK 25**, **Gradle 9.9**, and **Rust (Cargo)**.

```powershell
cargo fmt --manifest-path native/Cargo.toml
cargo test --release --manifest-path native/Cargo.toml
cargo build --release --manifest-path native/Cargo.toml
Copy-Item -Force native/target/release/fcr_native.dll src/main/resources/native/windows-x86_64/fcr_native.dll
gradle build             # Build all targets (26.1 through 26.4.1)
gradle :26.4.1:test      # Run Minecraft 26.4.x tests
gradle :26.4.1:runClient
```

FCR uses [Stonecutter](https://stonecutter.kikugie.dev) to build **26.1, 26.1.2, 26.2, 26.3, 26.4 and 26.4.1** from one codebase. The Rust native library is identical across versions. Full technical docs live in [`docs/index.html`](docs/index.html) (served by GitHub Pages via `.github/workflows/pages.yml`), [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md), and [`native/chunk/IMPLEMENTATION.md`](native/chunk/IMPLEMENTATION.md).

## Credits & license

- **Author:** [Ahaduzzaman Khan](https://github.com/Ahaduzzamankhan)
- **Co-author:** FluxeniteMC

Licensed under the **Apache License, Version 2.0** — see [`LICENSE`](LICENSE).
