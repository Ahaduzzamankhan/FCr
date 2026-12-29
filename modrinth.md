# FCR — Fast Chunk Renderer

**Chunks load faster. Your game stays smooth.**

FCR is a performance mod that works alongside **Sodium** and helps your PC prepare new terrain
quicker — made for laptops, integrated graphics and anyone who explores a lot.

## ✨ What it does

- 🚀 **Faster chunk preparation** — the heavy visibility math runs in a speedy Rust engine
  built into the mod, so your PC spends less time working out which chunks are visible.
- 🎚️ **Calm frame pacing** — chunk building is budgeted against your frame times, so flying
  into new areas stutters less.
- 🔴 **Redstone burst handling** — rapid clocks, observers and pistons get folded together
  instead of flooding the chunk queue.
- 💧 **Smooth translucent layers** — water, glass and ice sorting gets extra help.
- 🛡️ **Automatic fallback** — if the native engine ever hiccups, FCR instantly switches to
  its built-in Java path. Your game keeps running, always.
- 💻 **Adapts to your PC** — worker budgets scale with your CPU cores and RAM automatically.

Sodium handles the rendering — FCR makes everything *underneath* it faster.

## 📦 Installation

1. Install **Fabric Loader 0.20.1** and **Fabric API** for Minecraft **26.3.x or 26.4.x**
2. Install **Sodium 0.9.4** (matching your Minecraft version)
3. Add **FCR** to your `mods` folder
4. Launch and play — FCR is on by default!

## ⚙️ Settings

Open **Video Settings → Sodium Options → FCR** page:

- **Rust Occlusion BFS** — fast visibility engine on/off
- **Worker Pacing** — budgeted chunk building on/off
- **Redstone Coalescing** — burst folding on/off
- **Translucent Sorting** — sorting helpers on/off
- **Performance Profile** — Balanced · Maximum Speed · Maximum Efficiency
- **Native Worker Limit / Batch Size** — fine-tune for your hardware

Press **F3** in-game to watch live FCR stats (batch per frame, prep time, folded marks).
Chat commands: `/fcr status`, `/fcr stats`, `/fcr bench start`, `/fcr bench stop`.

## 👥 Credits

- **Author:** Ahaduzzaman Khan
- **Co-author:** FluxeniteMC

🌐 Source & issues: https://github.com/Ahaduzzamankhan/FCr

## 📄 License

Apache License 2.0 — free to use and build on with attribution. See the LICENSE file in the
source repository.
