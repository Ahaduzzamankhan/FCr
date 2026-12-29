# FCR — Fast Chunk Renderer

<p>
  <img alt="Supported on Fabric" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/supported/fabric_vector.svg">
  <img alt="Requires Fabric API" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/requires/fabric-api_vector.svg">
  <a href="https://github.com/Ahaduzzamankhan/FCr"><img alt="Available on GitHub" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/available/github_vector.svg"></a>
  <img alt="Documentation on GitHub Pages" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/documentation/ghpages_vector.svg">
</p>

FCR is a lightweight Fabric mod that works next to **Sodium** and speeds up the CPU side of chunk preparation. Sodium still handles all rendering, shaders, and GPU work — FCR just helps the chunk pipeline run calmer and more predictably underneath it, especially on laptops and lower-core PCs.

Under the hood, FCR runs visibility checks in a small bundled **Rust** library (called via Java's FFM API) and falls back cleanly to Java if the native library ever fails to load.

## What's included

- **Rust Occlusion BFS** — handles 4,096-cell opaque bitsets and face-visibility masks in batched native calls.
- **Worker pacing** — caps Sodium's chunk-builder thread count based on your CPU cores and profile so the render thread and singleplayer world don't get starved.
- **Redstone burst folding** — spots rapid dirty-section updates from clocks, observers, and pistons and folds duplicates without dropping the final rebuild.
- **Translucent sorting helpers** — counts and coordinates water, glass, and ice sorting alongside Sodium.
- **Automatic Java fallback** — if anything native isn't available, FCR switches to its Java path automatically instead of crashing.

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

> **Tip:** *Maximum Efficiency* limits chunk building to 1 worker thread to save CPU and battery. Switch to *Balanced* or *Maximum Speed* if you want new terrain to load in quicker. Note that FCR doesn't change server-side terrain generation itself — pair it with a worldgen mod like C2ME if exploring fresh chunks at high render distance is your main bottleneck.

Press **F3** in-game to see live FCR counters, or run `/fcr status`, `/fcr stats`, `/fcr bench start`, and `/fcr bench stop`.

## Links & credits

- **Author:** [Ahaduzzaman Khan](https://github.com/Ahaduzzamankhan)
- **Co-author:** FluxeniteMC
- **Source & issues:** https://github.com/Ahaduzzamankhan/FCr

Licensed under the **Apache License, Version 2.0**.
