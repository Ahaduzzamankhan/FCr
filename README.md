<div align="center">
  <img src="src/main/resources/assets/fcr/icon.png" alt="FCR icon" width="96" height="96">
  <h1>FCR — Fast Chunk Renderer</h1>
  <p>A small Fabric mod that takes some of the CPU load off chunk preparation while Sodium handles rendering.</p>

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

FCR sits alongside **Sodium** for Minecraft **26.3.x** and **26.4.x**. Sodium stays in charge of the GPU pipeline, shaders, and rendering; FCR focuses on the CPU-heavy chunk prep work underneath it, using a bundled Rust library (FFM, ABI 5) with an automatic Java fallback if anything native fails to load.

It's built with laptops and lower-core CPUs in mind, where keeping chunk builds from starving the render thread matters more than chasing synthetic peak FPS.

## What it does

- **Rust occlusion BFS** — packs 4,096-cell opaque bitsets and solves face-visibility masks in a Rust batch call through Java's Foreign Function & Memory API.
- **CPU-aware worker pacing** — caps Sodium's chunk-builder thread count based on your cores and selected profile so the render thread and integrated server still have room to breathe.
- **Redstone rebuild folding** — tracks rapid dirty-section bursts from clocks, observers, and pistons and folds duplicate rebuilds without dropping the final update.
- **Translucent sorting helpers** — works alongside Sodium's sorter for water, glass, and ice layers.
- **Zero-crash fallback** — if the native library isn't available or doesn't match the expected ABI, FCR drops back to Java automatically and the game keeps running.

## Installation

1. Install **Fabric Loader 0.20.1** and **Fabric API** for Minecraft **26.3.x** or **26.4.1**.
2. Install **Sodium 0.9.4+** matching your Minecraft version.
3. Put the matching FCR jar (`fcr-0.1.3+26.3.jar` or `fcr-0.1.3+26.4.1.jar`) into your `mods` folder.
4. Launch the game. FCR turns itself on with sensible defaults.

## Settings & debug

Open **Video Settings → Sodium Options → FCR**. The settings page uses Sodium's own layout and search bar, with toggles for Rust Occlusion BFS, Worker Pacing, performance profile, native worker limit, and batch size.

Press **F3** in-game to see live FCR stats (batch per frame, prep time, folded redstone marks, active workers), or use the chat commands:

| Command | Description |
|---|---|
| `/fcr status` | Active engine, modules, and current worker budget |
| `/fcr stats` | FPS, compile counts, visibility, and pacing stats |
| `/fcr bench start` / `/fcr bench stop` | Starts or stops a CSV benchmark capture |

## Performance profiles

- **Balanced** — default for most machines; leaves some cores free for rendering and singleplayer.
- **Maximum Speed** — lets allowed threads push chunk prep as fast as possible.
- **Maximum Efficiency** — limits chunk building to 1 worker thread to keep CPU usage and battery draw low (new chunks will appear slower).

> Note: FCR accelerates chunk *preparation* and visibility checks, not server-side terrain generation. If brand-new chunks generate slowly on high render distance, a worldgen mod like C2ME helps with that side of the bottleneck.

## Building from source

You'll need **JDK 25**, **Gradle 9.9**, and **Rust (Cargo)**.

```powershell
cargo test --release --manifest-path native/Cargo.toml
cargo build --release --manifest-path native/Cargo.toml
Copy-Item -Force native/target/release/fcr_native.dll src/main/resources/native/windows-x86_64/fcr_native.dll
gradle :26.4.1:test     # Build and test Minecraft 26.4.x
gradle :26.3:build      # Build Minecraft 26.3.x
gradle :26.4.1:runClient
```

FCR uses [Stonecutter](https://stonecutter.kikugie.dev) to build both **26.3.x** and **26.4.x** from one codebase. The Rust native library is identical across both versions. Full technical docs live in [`docs/index.html`](docs/index.html) (served by GitHub Pages via `.github/workflows/pages.yml`) and [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## Credits & license

- **Author:** [Ahaduzzaman Khan](https://github.com/Ahaduzzamankhan)
- **Co-author:** FluxeniteMC

<p>
  <a href="https://github.com/Ahaduzzamankhan/FCr"><img alt="GitHub" height="34" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/social/github-singular_vector.svg"></a>
  <a href="docs/index.html"><img alt="GitHub Pages Documentation" height="34" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/documentation/ghpages_vector.svg"></a>
</p>

Licensed under the **Apache License, Version 2.0** — see [`LICENSE`](LICENSE).
