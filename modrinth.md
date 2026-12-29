# FCR — Fast Chunk Renderer

<p>
  <img alt="Supported on Fabric" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/supported/fabric_vector.svg">
  <img alt="Requires Fabric API" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/requires/fabric-api_vector.svg">
  <a href="https://github.com/Ahaduzzamankhan/FCr"><img alt="Available on GitHub" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/available/github_vector.svg"></a>
  <img alt="Documentation on GitHub Pages" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/documentation/ghpages_vector.svg">
</p>

FCR is a lightweight Fabric mod that works next to **Sodium** and speeds up the CPU side of chunk preparation — plus supported **Minecraft 26.4+** worldgen stages — using a small bundled **Rust** library (FFM, ABI 6, Worldgen ABI 1). Sodium still handles all rendering, shaders, and GPU work; FCR keeps the chunk pipeline calmer and more predictable underneath it, especially on laptops and lower-core PCs, and falls back cleanly to Java whenever a native library or worldgen node isn't supported.

## What's included

- **Rust Occlusion BFS** — handles 4,096-cell opaque bitsets and face-visibility masks in batched native calls.
- **Native biome upscaling (`26.4+`)** — runs `createBiomes` (Stage 4) in Rust with a single-biome chunk fast path, lazy fiddle computation, and reusable scratch buffers to avoid per-chunk GC churn.
- **Verified terrain AST & `MaterialRule` compiler (`26.4+`)** — compiles supported non-noise `NoiseRouter` subtrees and `MaterialRule` conditions into flat Rust bytecode with dynamic `BlockState` palettes and all-air section skipping. Noise/spline/warp nodes and `createNoiseBiomes` safely fall back to vanilla Java.
- **Worker pacing** — reserves 2 CPU cores (clamped `1..=8`) so the render thread and integrated server mob AI don't get starved.
- **Redstone burst folding** — spots rapid dirty-section updates from clocks, observers, and pistons and folds duplicates without dropping the final rebuild.
- **Translucent sorting helpers** — counts and coordinates water, glass, and ice sorting alongside Sodium.
- **Automatic Java fallback** — if anything native isn't available or a worldgen node is unsupported, FCR switches to its Java path automatically instead of crashing.

## Setup

1. Install **Fabric Loader 0.20.1** and **Fabric API** for Minecraft **26.3.x** or **26.4.x**.
2. Install **Sodium 0.9.4+** matching your Minecraft version.
3. Drop the matching **FCR** jar into your `mods` folder.
4. Launch and play — FCR is enabled out of the box.

## Options & commands

You'll find FCR inside **Video Settings → Sodium Options → FCR**, using Sodium's standard layout and search:

- **Rust Occlusion BFS** — toggle the native visibility engine
- **Worker Pacing** — toggle CPU-aware thread budgeting
- **Redstone Coalescing** — toggle burst folding
- **Translucent Sorting** — toggle sorting helpers
- **Performance Profile** — *Balanced*, *Maximum Speed*, or *Maximum Efficiency*
- **Native Worker Limit & Batch Size** — manual tuning if you want to override the defaults

> **Tip:** *Maximum Efficiency* limits chunk building to 1 worker thread to save CPU and battery. Switch to *Balanced* or *Maximum Speed* if you want new terrain to load in quicker. On **26.4+**, `createBiomes` and a verified subset of `buildTerrain` run in Rust, while full noise-driven terrain generation still runs in vanilla Java.

Press **F3** in-game to see live FCR counters, or run `/fcr status`, `/fcr stats`, `/fcr bench start`, and `/fcr bench stop`.

## Links & credits

- **Author:** [Ahaduzzaman Khan](https://github.com/Ahaduzzamankhan)
- **Co-author:** FluxeniteMC
- **Source & issues:** https://github.com/Ahaduzzamankhan/FCr

Licensed under the **Apache License, Version 2.0**.
