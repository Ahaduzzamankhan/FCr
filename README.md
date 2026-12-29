# FCR — Fast Chunk Renderer

![Version](https://img.shields.io/github/v/tag/Ahaduzzamankhan/FCr?label=version&color=38bdf8)
![Minecraft](https://img.shields.io/badge/Minecraft-26.4.1-7dd3fc)
![Sodium](https://img.shields.io/badge/Sodium-0.9.4%2B-fda4af)
![Java](https://img.shields.io/badge/Java-25-orange)
![Platform](https://img.shields.io/badge/Platform-Windows%20x86_64-lightgrey)
![License](https://img.shields.io/badge/License-Apache%202.0-blue)
![Build](https://img.shields.io/github/actions/workflow/status/Ahaduzzamankhan/FCr/native-build.yml?label=build)

**FCR makes your chunks load smarter.** It works right alongside Sodium and helps your PC prepare
new terrain faster — especially on smaller laptops and integrated graphics, where every bit of
CPU headroom counts.

**Author:** [Ahaduzzaman Khan](https://github.com/Ahaduzzamankhan) · **Co-author:** FluxeniteMC

🌐 [GitHub repository](https://github.com/Ahaduzzamankhan/FCr) · 🐛 [Report an issue](https://github.com/Ahaduzzamankhan/FCr/issues)

---

## 🚀 What FCR does for you

- **Faster chunk preparation** — FCR sends the heavy visibility math to a fast Rust engine
  (the same code that ships inside the mod), so your PC spends less time figuring out
  "which chunks can I actually see right now?"
- **Smoother frame pacing** — FCR watches your frame times and politely paces chunk building,
  so exploring new areas causes fewer stutter spikes.
- **Smarter rebuild handling** — rapid redstone clocks, observers and pistons causing storms
  of chunk rebuilds? FCR spots the bursts and folds duplicates together.
- **Tidy translucent sorting** — water, glass and ice layers get counted and handled smoothly
  alongside Sodium's sorter.
- **Automatic safety net** — if anything native ever hiccups, FCR instantly falls back to the
  built-in Java path. The game never crashes because of it; you just keep playing.
- **Built for every PC size** — worker budgets adapt to your CPU cores and RAM automatically,
  leaving headroom for the render thread and your singleplayer world.

Sodium stays in charge of rendering (it's great at it!) — FCR makes the CPU side of chunk
loading quicker and calmer underneath it.

## 🎮 How to use it

1. Install **Fabric Loader 0.20.1**, **Fabric API** and **Sodium 0.9.4+** for Minecraft 26.4.1.
2. Drop the FCR jar into your `mods` folder, next to Sodium.
3. Launch the game — that's it! FCR is on by default.

### Settings

Open **Sodium Options** in the video settings menu and look for the **FCR** page — it lives
right inside Sodium's screen, with Sodium's own style and search. You'll find:

- **Rust Occlusion BFS** — the fast visibility engine
- **Worker Pacing** — calm, budgeted chunk building
- **Performance Profile** — Balanced / Maximum Speed / Maximum Efficiency
- **Native Worker Limit & Batch Size** — fine-tuning for your PC

Press **F3** while playing to see live FCR stats in the debug screen (batch per frame,
prep time, folded redstone marks, active workers).

### Commands

| Command | What it shows |
|---|---|
| `/fcr status` | Engine, modules and what's active right now |
| `/fcr stats` | FPS, compiles, visibility and pacing numbers |
| `/fcr bench start` / `/fcr bench stop` | Records a benchmark CSV you can compare |

## ⚙️ Performance profiles

- **Balanced** — the sweet spot for most PCs (reserves some cores for rendering)
- **Maximum Speed** — every allowed thread works on chunk prep: fastest loading
- **Maximum Efficiency** — minimum CPU overhead: great for laptops on battery

## 🛠️ For developers

Requirements: JDK 25, Gradle 9.9, Rust (Cargo), Minecraft 26.4.1, Sodium 0.9.4.

```powershell
cargo test --release --manifest-path native/Cargo.toml
cargo build --release --manifest-path native/Cargo.toml
Copy-Item -Force native/target/release/fcr_native.dll src/main/resources/native/windows-x86_64/fcr_native.dll
gradle :26.4.1:test          # Minecraft 26.4.x build + tests
gradle :26.3:build           # Minecraft 26.3.x build
```

FCR supports Minecraft **26.3.x and 26.4.x** through
[Stonecutter](https://stonecutter.kikugie.dev) — one shared codebase, a separate jar per
version (`fcr-0.1.3+26.3.jar`, `fcr-0.1.3+26.4.1.jar`). The Rust native library is identical
for every version. Dev client: `gradle :26.4.1:runClient`. Architecture notes live in
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

## 👥 Credits

- **Author:** Ahaduzzaman Khan
- **Co-author:** FluxeniteMC

Made with Rust 🦀 and Java ☕ for Minecraft 26.4.1.

## 📄 License

Licensed under the **Apache License, Version 2.0** — see [`LICENSE`](LICENSE). You're welcome
to use, study and build on FCR with attribution.

---

*FCR — Fast Chunk Renderer · Minecraft 26.4.1 · Sodium 0.9.4+*
