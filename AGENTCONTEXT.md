# AGENTCONTEXT.md — FCR Verified Technical Context & API Summary

## 1. Current Verified State (What's Already Done)

### Rust Native Engine (`native/src/`)
- **`mesh.rs`**
  - Fixed fluid double-offset in `mesh_fluids()` (vertices stay block-local `[0..1]`).
  - Added vanilla fluid weighted corner-height averaging (`fluid_height_at`, `avg_corner_height`, `0.8` ×10 weight, `0.001` top inset) matching `FluidRenderer.java:105-259, 275-320`.
  - Added missing fluid bottom face (`render_down`) and horizontal side backfaces for underwater parity (`FluidRenderer.java:173-186, 269-272`).
  - Added optional `offsets: Option<&'a [f32]>` (`blockState.getOffset(pos)`) applied in `emit_block_quad()` before `pack_position(...)`.
  - Added optional `cull_mask: Option<&'a [u8]>` (`Block.shouldRenderFace` bits `0..5` = `DOWN..EAST`) with fallback to `solid_at`.
  - Added `compile_section_with_offsets(...)` and `compile_section_v2(...)` while keeping `compile_section(...)` backwards-compatible.
  - Added/updated unit tests: `mesh_layout_matches_terrain_buffer_format`, `solid_neighbor_culls_block_face`, `sodium_style_fluid_generates_top_and_sides` (expects `10` quads for isolated fluid block), `compile_section_with_offsets_shifts_packed_position`, and `cull_mask_overrides_solid_face_culling`.
- **`renderer.rs`**
  - **Critical fix**: reverted `baked_buffer_offset` from `(quads * 8)` back to `(quads * 2)` (and unit test `assert_eq!(draw.baked_buffer_offset, 4)`), matching `BindGroupLayouts.java:50`, `TerrainRenderPipelineVariant.java:15-17`, `RenderPipelines.java:246-249`, and `LevelRenderer.java:671-676`.
- **`api.rs`**
  - Kept `fcr_section_compile` intact.
  - Exported `fcr_section_compile_with_offsets` (nullable trailing `offsets: *const f32`, length `4096 * 3`).
  - Exported `fcr_section_compile_v2` (nullable trailing `offsets: *const f32` and `cull_mask: *const u8`, length `4096`).

### Java Integration (`src/main/java/dev/fcr/`)
- **`NativeBindings.java` & `NativeEngine.java`**
  - Wired `sectionCompileWithOffsets` (13 params) and `sectionCompileV2` (14 params) with automatic fallback chain: `v2` → `withOffsets` → `compileSection`.
- **`FcrSectionCompiler.java`**
  - Added `part.getQuads(null)` unculled quads with `dir = 6` sentinel (`ModelBlockRenderer.java:129`).
  - Cropped flowing fluid side-sprite UVs to `[0..0.5]` (`FluidRenderer.java:247-251`).
  - Extracted per-cell `blockState.getOffset(cursor)` and exact vanilla `Block.shouldRenderFace(state, neighborState, dir)` bitmasks.
  - Added `ThreadLocal<SectionScratch>` reusing all 9 primitive arrays (~196 KiB/section) plus `MutableBlockPos` cursors and cached `Direction.values()`.
- **`FcrNativeRenderer.java`**
  - Collapsed 3 separate `NativeEngine.rendererDraw` loops per layer into 1 loop.
  - Added one-time per-layer `[FCR-DIAG]` logging (`face0` hex, `idx`, `quads`, `bakedByte`, `size`, first vertex `pos`/`uv`).
  - Replaced per-upload `ByteBuffer.allocateDirect(size)` with reusable direct `uploadStaging` (`acquireStagingBuffer(...)`).
  - Bounded `flushGpuCommands()` using `FcrGpuProfile` command & byte budgets.
  - Exposed `shouldScheduleSectionRebuild(long)` and `redstoneCoalescedCount()` backed by `RedstoneUpdateCoalescer`.
- **`FcrGpuProfile.java` *(new)***
  - Classifies `INTEGRATED` vs `DEDICATED` from `RenderSystem.getDevice().getDeviceInfo()`:
    - `INTEGRATED`: `256` cmds/frame, `1 MiB`/frame upload cap, `128 KiB` initial staging, `25 ms` redstone coalesce window.
    - `DEDICATED`: `2048` cmds/frame, `4 MiB`/frame upload cap, `512 KiB` initial staging, `12 ms` redstone coalesce window.
- **`RedstoneUpdateCoalescer.java` *(new)***
  - Zero-allocation fixed 512-slot open-addressed primitive `long[]` table folding rapid duplicate dirty-section bursts.
- **`RendererOverrideJar.java` & `FcrMixinConfigPlugin.java`**
  - Disabled `mixin.features.gui.hooks.settings` alongside `mixin.core` and `mixin.features.render.{world,entity,immediate,particle}` when Sodium is present.
  - `fabric.mod.json` lists `sodium` only under `"suggests"`.
  - `SodiumTextureAtlasCompatMixin` and `SodiumChunkBuilderMixin` are strictly gated on `FabricBootstrap.sodiumFamilyLoaded()`.
- **`.gitignore`**
  - Ignores `decompiled/`, `logs/`, `*.log`, `.freebuff/`, IDE files, OS clutter, and temp files.

---

## 2. Native ABI 3 Summary (`fcr_native.dll`)

### Section Compilation Exports
All return `i32` (`> 0` on success, `<= 0` on failure) and write a `u64` mesh handle to `out_handle`.

| Symbol | Extra Trailing Args | Notes |
| --- | --- | --- |
| `fcr_section_compile` | *(none)* | Base ABI 3: `(engine, out, sx, sy, sz, modelIds, fluidIds, fluidColors, heights, solid, light, tints)` |
| `fcr_section_compile_with_offsets` | `offsets: *const f32` (`4096 * 3`, nullable) | Adds `blockState.getOffset(pos)` before `pack_position` |
| `fcr_section_compile_v2` | `offsets: *const f32`, `cull_mask: *const u8` (`4096`, nullable) | Adds exact `Block.shouldRenderFace` per-cell bitmask (bits `0..5` = `DOWN..EAST`) |

### Array Lengths
- `modelIds`, `fluidIds`, `fluidColors`, `heights`, `cull_mask`: `4096` (`16 * 16 * 16`)
- `tints`, `offsets`: `4096 * 3`
- `solid`, `light`: `5832` (`18 * 18 * 18`, border-inclusive `-1..=16`)

### Other Key ABI 3 Renderer/Scheduler Symbols
- Scheduler: `fcr_sched_configure`, `fcr_sched_add`, `fcr_sched_remove`, `fcr_sched_set_camera`, `fcr_sched_set_camera_motion`, `fcr_sched_poll`, `fcr_sched_poll_batch`, `fcr_sched_size`, `fcr_sched_clear`, `fcr_sched_report_frame_time`, `fcr_sched_set_pacing_limits`, `fcr_sched_stats`
- Registration: `fcr_model_register`, `fcr_fluid_register`
- Meshes: `fcr_mesh_layer_ptr`, `fcr_mesh_layer_len`, `fcr_mesh_layer_copy` (preferred safe copy), `fcr_mesh_destroy`, `fcr_mesh_visibility`, `fcr_mesh_quad_count`
- Renderer: `fcr_renderer_begin_frame`, `fcr_renderer_attach`, `fcr_renderer_detach`, `fcr_renderer_gpu_command`, `fcr_renderer_gpu_ready`, `fcr_renderer_build_layer`, `fcr_renderer_draw`, `fcr_renderer_shutdown`

---

## 3. Verified Minecraft 26.4.1 Format Facts (`decompiled\`)
- **`BindGroupLayouts.java:50`**: `TERRAIN_VERTEX_TEXEL_FORMAT = GpuFormat.RGBA32_UINT` (`blockSize() = 16` bytes)
- **`TerrainRenderPipelineVariant.java:15-17`**: `vertexFaceSize = 32` bytes (`2` texels), `vertexBakedFaceSize = 128` bytes (`8` texels; `32` bytes per corner)
- **`RenderPipelines.java:246-249`**:
  - `PER_FACE_INCREMENT = 32 / 16 = 2`
  - `PER_BAKED_FACE_INCREMENT = 128 / 16 = 8`
  - `PER_BAKED_FACE_VERTEX_INCREMENT = 128 / 4 / 16 = 2`
- **`LevelRenderer.java:671-676`**: `bakedFaceStartIndex = (slice.vertexBufferOffset() + faceCount * 32) / 16` → `quads * 2` when `vertexBufferOffset == 0`
- **`SectionBufferBuilder.java`**:
  - `packPositionChannel(f) = Math.round(f * 15.0f) + 7 & 0xFF`
  - `+0`: `positionPacked = pack(z)<<16 | pack(y)<<8 | pack(x)`
  - `+5..+7`: `ARGB.toABGR(color)` RGB bytes
  - `+8..+11`: `brightnessPacked`
  - `+12..+19`: `lightCoordsPacked` (`(block << 4) | (sky << 12)` per corner, 16-bit LE)
  - `+20..+23`: `bakedQuadIndex`
- **`UVPair.pack(u, v)`**: `high = floatToIntBits(v)`, `low = floatToIntBits(u)`, `high << 32 | low`
- **`ModelBlockRenderer.java:72, 129, 176`**: `state.getOffset(pos)`, `part.getQuads(null)` unculled quads, `Block.shouldRenderFace(state, neighborState, direction)`
- **`FluidRenderer.java:105-291`**: weighted corner-height averaging, `0.001` inset, `stillSprite` top face, `flowingMaterial()` cropped `[0..0.5]` sides, `renderDown` bottom face, `addBackFace` underwater parity
- **`ChunkSectionsToRender.java:137`**: vanilla `DrawSeparate` batches via `renderPass.drawMultipleIndexed(drawGroup.draws, List.of("ChunkSection"), this.chunkSectionInfos)`

---

## 4. Known Runtime Facts & Gotchas
- **Last no-Sodium log (`run\logs\latest.log`, `17:49:53`)**: `[FCR-DIAG]` confirmed valid extracted data (`avgSky=14.09..14.31`, white/tinted RGB, sky light `13/7`, valid atlas UVs). That run loaded the `5:48:09 PM` DLL which still had the `baked_buffer_offset = quads * 8` bug (now fixed in source, **pending rebuild**).
- **Direct buffers required**: RenderPearl OpenGL backend calls `glNamedBufferStorage` via `MemoryUtil.memAddress()`; passing heap buffers crashes Intel `ig9icd64.dll`. Always use direct `ByteBuffer` (`uploadStaging`).
- **No GPU buffer creation inside an active `RenderPass`**: `flushGpuCommands()` must run in `beginFrame()`, outside any `RenderPass`, otherwise sampler bindings get corrupted on Intel OpenGL.
- **Sodium `0.9.4` options**: exposes 37 `mixin.*` keys with no fine-grained `mixin.core.render.world` key (only top-level `mixin.core`).
- **Build constraint**: `cargo`, `gradle`, and `java` cannot run in restricted agent sandboxes (`PermissionDenied` on `.cargo`, `.jdks`, `.gradle\caches`); run rebuilds in local PowerShell.

---

## 5. Pending Next Actions
1. Rebuild DLL + Windows-only jar and verify no-Sodium rendering visually (`run\logs\latest.log`).
2. Complete remaining vanilla meshing parity (see `TASKS.md`).
3. Build FCR's own powerful, simple, beautiful Video/Options Settings GUI + Sodium-API mod GUI compatibility bridge.
4. Implement shared uber-buffer allocation and multi-draw batching for Sodium-beating FPS.
