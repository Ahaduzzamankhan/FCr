# FCR — Fast Chunk Renderer

<p>
  <img alt="Supported on Fabric" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/supported/fabric_vector.svg">
  <img alt="Requires Fabric API" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/requires/fabric-api_vector.svg">
  <a href="https://github.com/Ahaduzzamankhan/FCr"><img alt="Available on GitHub" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/available/github_vector.svg"></a>
  <img alt="Documentation on GitHub Pages" height="36" src="https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/compact/documentation/ghpages_vector.svg">
</p>

Exploring new terrain shouldn't mean watching chunks pop in slowly — or your laptop fans screaming. **FCR** works alongside **Sodium** to make your world load, generate, and rebuild chunks faster and more smoothly, especially on laptops and smaller PCs.

Sodium still handles all the graphics and shaders. FCR takes care of the heavy lifting behind the scenes: preparing chunks, generating new terrain, and keeping your frame rate steady while everything else catches up.

## What FCR does for you

- **New terrain loads faster** — when you fly, sprint, or ride into unexplored areas, FCR generates chunks (terrain, caves, ores, biomes, surface detail) much faster than vanilla on its own.
- **Smoother exploring** — less stuttering and fewer frame drops while the world streams in around you.
- **Laptop-friendly** — FCR is tuned to not hog every CPU core. It leaves breathing room for rendering and Minecraft itself, so games feel responsive instead of choked — and battery lasts longer.
- **Redstone-heavy contraptions stay smooth** — rapid block updates from clocks, observers, and pistons get folded into single rebuilds instead of lag spikes.
- **Same world layout, alpha parity in progress** — FCR generates the same overall mountains, valleys, caves, and biomes from your seed. In current alpha color-coded pixel-diff testing (density cell mode `8`, clouds off, excluding sky), non-sky pixels measure **28.2% nearly identical (green)**, **37.0% close (yellow)**, and **34.8% mismatched (red)** — **65.2% matching or close overall** (with an estimated camera offset between captures of ~0.5–0.8 blocks forward, ~0.5 blocks down, ~1–1.5° yaw left, and ~1.3° pitch up, which inflates cliff/edge diffs), with remaining visual differences mostly on steep cliff bands, trees/foliage, and minor ore/feature placement. If FCR ever meets worldgen it doesn't recognise (for example from a datapack), it simply steps aside and lets vanilla handle it — no crashes, no broken chunks.

## Works with your setup

- **Minecraft 26.1, 26.1.2, 26.2, 26.3, 26.4, and 26.4.1** on Fabric (pick the FCR jar that matches your Minecraft version).
- **Sodium** for rendering — FCR is designed to sit right next to it.
- Works out of the box with sensible defaults. No configuration needed to get the benefits.

## Installation

1. Install **Fabric Loader 0.20.1** and **Fabric API** for your Minecraft version.
2. Install **Sodium** matching your Minecraft version.
3. Put the matching **FCR game jar** (for example, `fcr-0.1.5+26.4.x.jar` or `fcr-0.1.5+26.1.x.jar`) into your `mods` folder. Do **not** install the `-sources.jar` file.
4. Launch and play — FCR is already on.

## Settings (optional)

FCR lives inside Sodium's own settings screen: **Video Settings → Sodium Options → FCR**. You don't need to change anything, but you can pick how aggressive FCR should be:

- **Performance Profile**
  - *Balanced* — the default. Good speed without starving the game.
  - *Maximum Speed* — push chunk loading as fast as your PC allows.
  - *Maximum Efficiency* — gentle on CPU and battery; great for laptops, though new terrain appears a bit slower.
- **Worker Pacing** — keeps background chunk work from stealing cores your game needs.
- **Redstone Coalescing** — smooths out rebuild bursts from fast contraptions.
- **Rust Occlusion BFS & Translucent Sorting** — extra speed for chunk visibility and water/glass rendering. Leave these on.
- **Native Worker Limit & Batch Size** — manual tuning knobs if you like to tinker.
- **World Generation** — *Native Terrain Generation* runs terrain/biome generation in Rust (on by default); *Chunk Loading Mode* lets you pick the classic order, View-Ahead pre-loading (chunks where you're heading), or Surrounded pre-loading (even all around you up to render distance); *CSP Density Pruning* is an experimental speed option, off by default; *Custom Datapack Worldgen* is an experimental option, off by default, that runs custom datapack worldgen (including domain-warp nodes) in Rust.
- **Isolated Generation** — chunk generation runs inside its own CPU budget so mobs and gameplay stay smooth while heavy loading happens.
- **Diagnostics & Memory** — profiling counters and shared block-entity snapshots.

Most settings apply straight away. The ones the game marks as needing a restart are the Sodium rendering hooks and the native engine size changing.

Press **F3** while playing to see live FCR/FACP counters, or chat commands are available: `/fcr status`, `/fcr stats`, `/fcr bench start`, `/fcr bench stop`.

## Good to know

- Downloaded a worldgen datapack? Turn on *Custom Datapack Worldgen (Experimental)* in FCR settings to run it natively. With the option off, or for anything FCR does not understand, it falls back to Minecraft's normal generator — the datapack still applies and your world stays intact.
- **C2ME is incompatible with FCR.** Fabric Loader will stop startup and report the conflict if both are installed. Choose FCR or C2ME; don't put both in your `mods` folder.
- On multiplayer servers, chunk *generation* happens on the server — FCR still speeds up everything on your client while you play.

## Links & credits

- **Author:** [Ahaduzzaman Khan](https://github.com/Ahaduzzamankhan)
- **Co-author:** FluxeniteMC
- **Source & issues:** https://github.com/Ahaduzzamankhan/FCr

Licensed under the **Apache License, Version 2.0**.
