# TASKS.md — FCR Roadmap (Done & Remaining to 200% Beyond Sodium)

> Complexity tags: `[Easy]` | `[Medium]` | `[Hard]`

## Done
- [x] Rust ABI 3 core engine, scheduler pacing, frustum culling, and RenderPearl executor — `[Hard]`
- [x] Fix `baked_buffer_offset` (`quads * 8` → `quads * 2`) matching `26.4.1` `RGBA32_UINT` texels — `[Easy]`
- [x] Fix fluid double-offset in `mesh_fluids()` (block-local `[0..1]`) — `[Easy]`
- [x] Add `part.getQuads(null)` unculled quads (`dir = 6` sentinel) for bamboo/grass/flowers/torches — `[Easy]`
- [x] Crop flowing fluid side-sprite UVs to `[0..0.5]` — `[Easy]`
- [x] Wire per-cell `blockState.getOffset(pos)` via `fcr_section_compile_with_offsets` — `[Medium]`
- [x] Wire exact vanilla `Block.shouldRenderFace` face-culling bitmask via `fcr_section_compile_v2` — `[Medium]`
- [x] Add vanilla fluid corner-height averaging, bottom face (`renderDown`), and side backfaces — `[Medium]`
- [x] Collapse 3× FFM `rendererDraw` loops into 1 loop per layer + add `[FCR-DIAG]` logging — `[Easy]`
- [x] Add `ThreadLocal<SectionScratch>` in `FcrSectionCompiler` (eliminates ~196 KiB/section GC churn) — `[Easy]`
- [x] Add reusable direct `uploadStaging` `ByteBuffer` in `FcrNativeRenderer` — `[Easy]`
- [x] Add `FcrGpuProfile` (`INTEGRATED` vs `DEDICATED`) with tuned flush/upload/staging/coalesce budgets — `[Medium]`
- [x] Add zero-allocation `RedstoneUpdateCoalescer` primitive ring table — `[Easy]`
- [x] Remove hard Sodium dependency (`sodium` only in `suggests`, optional mixin gating, disable broken Sodium Video Settings hook) — `[Easy]`
- [x] Add Rust unit tests (`mesh_layout_matches_terrain_buffer_format`, `solid_neighbor_culls_block_face`, `sodium_style_fluid_generates_top_and_sides`, `compile_section_with_offsets_shifts_packed_position`, `cull_mask_overrides_solid_face_culling`) — `[Easy]`
- [x] Update `.gitignore` for `decompiled/`, logs, `.freebuff/`, IDE, OS, and temp files — `[Easy]`

---

## Remaining — Vanilla Parity & Verification
- [ ] No-Sodium runtime verification (`baked_buffer_offset = quads * 2` + `Block.shouldRenderFace` + fluids + `[FCR] GPU profile:` log) — `[Easy]`
- [ ] Wire `RedstoneUpdateCoalescer` into vanilla dirty-section enqueue hook — `[Easy]`
- [ ] Position-seeded random model variants (`blockState.getSeed(blockPos)`) — `[Easy]`
- [ ] Fluid flowing top-face UV rotation (`Mth.atan2(flow.z, flow.x)`) — `[Easy]`
- [ ] Fluid `UP` backward face & glass/leaves overlay sprite — `[Easy]`
- [ ] Cross-chunk biome color blending — `[Medium]`
- [ ] Exact non-cubic weighted AO (`BlockModelLighter.java:140-160`) — `[Medium]`
- [ ] Per-quad translucent sorting on camera move — `[Medium]`

## Remaining — FCR Own Options/Video Settings & Sodium-API Mod GUI
- [ ] Design & build FCR's own **Options / Video Settings** screen (more powerful, simpler, and cleaner than Sodium's: instant search, one-click presets for Potato/iGPU/Balanced/Ultra, live FPS/RAM/VRAM impact badges, detected GPU tier display, clean dark UI, reset-to-defaults) — `[Medium]`
- [ ] Replace/integrate **Options → Video Settings** entry cleanly with FCR's screen (with optional one-click toggle back to vanilla Video Settings) — `[Easy]`
- [ ] Add **Sodium-API mod GUI compatibility bridge** so mods using Sodium's config/options APIs (e.g., Sodium Extra, Iris, Reef/etc.) display their settings cleanly inside FCR's GUI and work without crashing when Sodium is absent or bypassed — `[Hard]`
- [ ] Add live in-game telemetry/debug pane inside FCR Settings (GPU tier, upload budget, draw count, buffer count, redstone updates coalesced) — `[Easy]`

## Remaining — Surpassing Sodium (110% → 200%)
- [ ] Visible-only animated texture culling — `[Medium]`
- [ ] Automated benchmark harness (FPS, 1% lows, 0.1% lows, RAM/VRAM, GC) — `[Medium]`
- [ ] Off-heap / zero-GC chunk snapshot extraction — `[Medium]`
- [ ] OpenGL 3.3 fallback batching for iGPUs — `[Medium]`
- [ ] Camera-velocity predictive chunk prefetch & priority streaming — `[Medium]`
- [ ] Multithreaded async pipeline compilation & shader cache — `[Medium]`
- [ ] Shared uber-buffer GPU memory allocator — `[Hard]`
- [ ] Multi-draw batching (`drawMultipleIndexed` / `drawIndexedIndirect`) — `[Hard]`
- [ ] Persistent mapped / ring-buffered GPU uploads — `[Hard]`
- [ ] Native Rust occlusion culling (hierarchical Z / graph flood) — `[Hard]`
- [ ] FRAPI custom block model support — `[Hard]`
- [ ] Modded fluid renderer compatibility — `[Hard]`
- [ ] Connected textures & emissive layer support — `[Hard]`
- [ ] Cross-GPU driver QA (Intel, AMD, NVIDIA) & long-session stability testing — `[Hard]`
- [ ] Iris / shaderpack pipeline support — `[Hard]`
- [ ] SIMD (AVX2/NEON) vectorized meshing & light/AO packing in Rust — `[Hard]`
- [ ] Zero-copy Java-to-Rust shared chunk region arena (FFM) — `[Hard]`
- [ ] Native entity, block-entity & particle instanced batching — `[Hard]`
- [ ] Temporal / GPU-driven Hi-Z occlusion culling (dGPU path) — `[Hard]`
- [ ] Built-in adaptive LOD / distant terrain mesh simplification — `[Hard]`
- [ ] Compressed vertex formats & GPU-side unpacking (lower VRAM bandwidth for iGPUs) — `[Hard]`
- [ ] Optional Vulkan / modern backend support beyond OpenGL 3.3 — `[Hard]`
