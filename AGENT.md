# AGENT.md — FCR (Fast Chunk Renderer) Engineering Guide

## Mission
Build **FCR** into a fast Rust-accelerated **Sodium integration** for **Minecraft 26.4.1**: Sodium remains the sole renderer, while FCR offloads visibility BFS, paces chunk-builder workers, observes redstone rebuild bursts and helps translucent sorting — with a pure-Java fallback for every native path. Settings live in Sodium's options screen (FCR page).

## Target Environment
- **Repo**: `C:\Users\Fluxenite\Documents\FCr`
- **Stack**: Minecraft `26.4.1`, Fabric Loader `0.20.1`, Java `25`, ModMenu `22.+`, `mod_version=0.1.3`, optional `sodium_version=0.9.4+mc26.4`
- **Source of Truth (Vanilla Formats & Rules)**: `C:\Users\Fluxenite\Documents\FCr\decompiled\`
- **Hardware Baseline**: `i5-6500` (4 cores), `Intel(R) HD Graphics 530`, `OpenGL 3.3.0 - Build 31.0.101.2111`, `1280x720`, `Multi-draw: Off`
- **Primary Log**: `run\logs\latest.log` (and legacy `FastClient.log`)

## Architecture Overview (Core → Advanced)
1. **Rust Native Engine (`native/src/`)**
   - `mesh.rs` — Section meshing, face culling, AO/smooth lighting, tinting, fluid corner-height averaging, bottom & side-backface fluid quads, per-cell `blockState.getOffset(pos)`, baked-quad deduplication, and `terrain.vsh` vertex/baked buffer packing.
   - `renderer.rs` — Resident section store, frustum culling, per-layer draw list sorting (front-to-back solid/cutout, back-to-front translucent), `baked_buffer_offset = quads * 2` calculation, and GPU resource lifecycle queue.
   - `scheduler.rs` — Native priority queue, deduplication, camera-motion re-keying, look-ahead weighting, adaptive batch polling, and upload-budget pacing.
   - `api.rs` — Backwards-compatible C ABI 3 exports (`fcr_section_compile`, `fcr_section_compile_with_offsets`, `fcr_section_compile_v2`, renderer & scheduler handles).
2. **Java Bridge & RenderPearl Executor (`src/main/java/dev/fcr/`)**
   - `nativeengine/NativeBindings.java` & `compatibility/nativebridge/NativeEngine.java` — Java 25 FFM bindings with automatic fallback to older symbols when an older DLL is loaded.
   - `integration/renderer/FcrSectionCompiler.java` — Extracts state, light, tints, `getOffset(pos)`, `Block.shouldRenderFace` bitmasks, and model/fluid templates using `ThreadLocal<SectionScratch>` (zero per-section array allocations).
   - `integration/renderer/FcrNativeRenderer.java` — Executes RenderPearl draw passes on the render thread, reuses a single direct `ByteBuffer uploadStaging`, bounds GPU buffer flushes using `FcrGpuProfile`, and logs one-time `[FCR-DIAG]` diagnostics.
   - `integration/renderer/FcrGpuProfile.java` — Detects `INTEGRATED` vs `DEDICATED` GPU and selects memory/upload/coalesce budgets.
   - `core/scheduler/RedstoneUpdateCoalescer.java` — Zero-allocation 512-slot primitive table folding rapid duplicate dirty-section marks from redstone clocks, observers, repeaters, and pistons.
   - `integration/fabric/gui/FcrConfigScreen.java` — FCR's own settings UI (ModMenu + pause menu).
3. **Optional Sodium Compatibility (`FcrMixinConfigPlugin.java`)**
   - `fabric.mod.json` lists `sodium` only under `"suggests"` (never `"depends"`).
   - `SodiumTextureAtlasCompatMixin` and `SodiumChunkBuilderMixin` are strictly gated on `FabricBootstrap.sodiumFamilyLoaded()`.

## What to Do Next (Priority Order)
1. **Verify No-Sodium Runtime Build**: Confirm terrain renders lit and textured without Sodium after the `baked_buffer_offset = quads * 2`, `Block.shouldRenderFace`, and fluid fixes.
2. **Finish Vanilla 26.4.1 Meshing Parity**: Position-seeded random model variants, fluid flowing top-face UV rotation, `UP` backward face + glass/leaves overlay sprite, exact non-cubic weighted AO (`BlockModelLighter`), and per-quad translucent sorting.
3. **Wire `RedstoneUpdateCoalescer`**: Hook `FcrNativeRenderer.shouldScheduleSectionRebuild(long)` into the vanilla dirty-section enqueue path without dropping the final state of a burst.
4. **Build FCR's Own Superior Options/Video Settings UI & Sodium-API Mod GUI Support**:
   - Design FCR's own **Video & Options Settings** screen to be **more powerful, cleaner, and simpler than Sodium's** (search, profiles/presets, live impact badges for FPS/RAM/VRAM, iGPU/dGPU auto-tuning display, clean visual layout, instant toggle feedback, and reset-to-defaults).
   - Provide **compatibility/bridge support for Sodium-API mod GUIs** (e.g., Sodium Extra, Iris, ModMenu option pages) so third-party mod option tabs and buttons render cleanly inside FCR's GUI or vanilla Video Settings without crashing or going blank when Sodium's renderer is disabled or absent.
5. **Close the Sodium Performance Gap (110% → 200%)**: Shared uber-buffer allocator, `drawMultipleIndexed` / `drawIndexedIndirect` multi-draw batching with OpenGL 3.3 iGPU fallback, visible-only animated texture culling, persistent ring-buffered uploads, SIMD Rust meshing, zero-copy FFM region arena, and FRAPI/Iris compatibility.

## Engineering Ground Rules
- **Verify against `decompiled\`** before changing any vertex format, UV packing, culling rule, fluid formula, or RenderPearl binding.
- **Keep native ABI backwards-compatible**: add new versioned exports (e.g., `fcr_section_compile_v2`) rather than breaking existing symbols.
- **Optimize for iGPUs first**: avoid per-frame/per-section heap churn, avoid `ByteBuffer.allocateDirect` in loops, and keep CPU meshing + bounded uploads smooth on unified memory.
- **Be honest about capabilities**: do not invent unsupported OpenGL 3.3 compute shaders or claim a build/test passed without actually executing it and inspecting exit codes.
- **Never commit `decompiled/`, `*.log`, `build/`, `.gradle/`, or `run/`** (already covered by `.gitignore`).

## Rebuild & Verify Commands (PowerShell)
```powershell
cd C:\Users\Fluxenite\Documents\FCr
cargo test --release --manifest-path native/Cargo.toml
gradle fcrNativeHost
gradle clean build -x test

$src = "build\libs\fcr-0.1.3.jar"
$dst = "build\libs\fcr-0.1.3-windows-only.jar"
Copy-Item $src $dst -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open($dst, [System.IO.Compression.ZipArchiveMode]::Update)
$zip.Entries | Where-Object { $_.FullName -like "native/*" -and $_.FullName -notlike "native/windows-x86_64/*" } | ToArray | ForEach-Object { $_.Delete() }
$zip.Dispose()
```
