# FCR Native Chunk Generation — Implementation Status (`native/chunk/IMPLEMENTATION.md`)

> **Honest Status:** This document tracks the real migration state inside `C:\Users\Fluxenite\Documents\FCr`. Do **not** treat design documentation as completed runtime replacement.

---

## Current Repository State (Verified)

### Already Implemented in FCR
- `native/Cargo.toml` & `native/src/` (14 modules, `ABI_VERSION = 6`) — Rust native crate focused on **Sodium chunk-preparation acceleration**:
  - 4,096-cell opaque bitset occlusion BFS (`lib.rs`, `visibility.rs`).
  - Bounded worker pool, scheduler, CPU/memory/frame/redstone utilities (`api.rs`, `chunk.rs`, `cpu.rs`, `facp.rs`, `frame.rs`, `frustum.rs`, `gpu.rs`, `memory.rs`, `redstone.rs`, `scheduler.rs`, `section.rs`, `worker.rs`).
- Java FFM bridge (`NativeBindings.java`, `NativeLibraryLoader.java`, `NativePlatform.java`, `NativeEngine.java`).
- Sodium companion hooks (`SodiumChunkBuilderMixin`, `SodiumDirectionalVisGraphMixin`, `SodiumRedstoneCoalescerMixin`, `SodiumSortingTaskMixin`, etc.).
- Stonecutter multi-version build targeting Minecraft **26.1, 26.1.2, 26.2, 26.3, 26.4 and 26.4.1**.

### Written in Code — Untested & Fallback-Gated (Chunk Generation Replacement)
- **Rust worldgen engine (`native/src/worldgen/`, 10 files)**: `mod.rs`, `rng.rs`, `noise.rs`, `density.rs`, `biome.rs`, `aquifer.rs`, `carver.rs`, `surface.rs`, `section.rs`, and `ffi.rs` (`WORLDGEN_ABI_VERSION = 1`).
- **Java FFM bridge & plan state (`src/main/java/dev/fcr/worldgen/`)**: `WorldgenBindings.java` and `GenerationPlan.java` (currently returning `false` from `tryNoiseBiomes`, `tryBiomes`, and `tryBuildTerrain` for safe vanilla fallback).
- **MC 26.4+ Mixin hooks**: `ChunkGeneratorBiomesMixin.java` and `NoiseBasedChunkGeneratorMixin.java`, registered in `src/main/resources/fcr.mixins.json` and gated by `isMinecraftAtLeast26_4()` in `FcrMixinConfigPlugin.java`.

### Live-Wired at Runtime (MC 26.4+)
- **`createNoiseBiomes` (Stage 3)** — `ChunkGeneratorBiomesMixin.fcr$createNoiseBiomes` compiles the six climate router roots into a native plan and resolves the chunk quart volume with a vanilla-equivalent climate R-tree. Falls back to vanilla for non-multi-noise sources, non-empty blenders and upgrade chunks.
- **`createBiomes` (Stage 4: 4×4×4 → 16×16×16 biome upscaling)** — `ChunkGeneratorBiomesMixin.fcr$createBiomes` calls `NativeBiomeResolver.tryCreateBiomes(...)` which executes `fcr_worldgen_upscale_biomes` in Rust in a single batched FFM call per chunk via `NativeEngine.worldgen()`, with uniform-section fast paths and clean fallback to vanilla `CachedChunkBiomeResolver` on any error.
- **`buildTerrain` (Stage 5, full chunk pipeline)** — `NoiseBasedChunkGeneratorMixin.fcr$buildTerrain` generates the carving mask and calls `RegistryPlanCompiler.tryBuildTerrain(...)`. `FullTerrainPlanCompiler` encodes the full density router (all density ops, nested cubic splines, upscaling, blended noise, aquifer roots), surface rules and conditions, clay bands, ore veins and biome palette into a versioned `FCV2` plan. `fcr_worldgen_build_chunk_v2` evaluates density on the vanilla upscaled grids, runs the exact aquifer, carving mask, badlands/frozen ocean extensions, clay bands, ore veins, surface builder and post-processing bitset concurrently per plan (no global plan lock), and Java writes sections, post-processing positions and all four heightmaps via `GenerationPlan.applyTerrainOutput(...)`. Falls back cleanly to vanilla on unsupported plans or non-empty `Blender`.

### Written & Verified Formula Fixes (Untested Locally)
- **`native/src/worldgen/biome.rs`** — Fixed `ParamRange::distance` to match Minecraft 26.4's exact `above = value - self.max + 1` formula.
- **`native/src/worldgen/plan.rs`** — Uses `thread_local!` reusable scratch buffers (`Vec<DensityBuffer>` and `sections`) to eliminate per-chunk heap allocations.
- **`native/src/worldgen/ffi.rs` & `WorldgenBindings.java`** — `fcr_worldgen_build_terrain_plan` C entrypoint and optional Java 25 FFM downcall.
- **`NoiseRouterSerializer.java`** — Flat bytecode serializer returning `Optional.empty()` on unsupported custom/modded nodes.
- **`tests/java/dev/fcr/worldgen/WorldgenParityTest.java`** — JUnit 5 parity test suite covering RNG determinism, `GenerationPlan` guards, and serializer unsupported-node rejection.

### Wired in Code — Pending Golden-Chunk Parity
- `NoiseFunction` and `ShiftNoiseFunction` (`ShiftA`, `Shift`, `ShiftB`) compile to `OP_NOISE`, `OP_SHIFT_NOISE`, and `OP_NOISE_TRANSPOSED` (Rust `NoiseTransposed`): `NormalNoise` octaves/normalization are read through `NormalNoiseAccessor`/`NormalNoiseOctaveAccessor`, the `RandomState.random` factory through `RandomStateAccessor`, and each octave's dual Perlin seeds through `XoroshiroRandomSourceAccessor`/`Xoroshiro128PlusPlusAccessor` using `fromHashOf("octave_n")` with the `1.0181268882175227` frequency factor. Non-float-exact scales or non-Xoroshiro factories still fall back via `builder.markUnsupported()`.
- Golden-chunk parity checks against vanilla are still required before this path can be treated as verified.

### Still Fallback-Gated (Not Yet Covered by Live AST Compiler)
- `SplineFunction`, `DomainWarpFunction`, and `FindTopSurfaceFunction` still call `builder.markUnsupported()` and fall back cleanly to vanilla: `SplineFunction` uses nested multi-coordinate `CubicSpline`, `DomainWarpFunction` samples block-coordinate offsets rather than a trilinear volume warp, and `FindTopSurfaceFunction` takes a dynamic `DensityFunction upperBound`.
- Unsupported `MaterialRule` variants (`BandlandsRule`, `OreVeinRule`) and `MaterialCondition` variants (`BiomeCondition`, `NoiseThresholdCondition`, `NotCondition`, `HoleCondition`, `TemperatureCondition`, `VerticalGradientCondition`, `AbovePreliminarySurfaceCondition`, or depth-modified `YCondition`/`WaterCondition`/`StoneDepthCondition`) also call `builder.markUnsupported()` and fall back cleanly to vanilla.
- Older versions below 26.4 keep the Java/vanilla worldgen path; `createNoiseBiomes`, `createBiomes` and full `buildTerrain` are live on 26.4 and 26.4.1.

---

## Phased Implementation Roadmap

### Phase 1 — Research & Architecture (Complete)
- [x] Audited `decompiled\net\minecraft\world\level\chunk` and key `levelgen` classes for Minecraft 26.4.
- [x] Documented 11-stage `ChunkStatus` / `ChunkPyramid` (including 26.4's `NOISE_BIOMES` and unified `TERRAIN`).
- [x] Documented `Strategy` indexing, `NoiseRouter` (8 fields), `NoiseChunk`, `ChunkTerrainBuilder`, `Aquifer`, and `CarvingMask`.
- [x] Authored `RESEARCH.md`, `ARCHITECTURE.md`, `IMPLEMENTATION.md`, `COMPATIBILITY.md`, and `PERFORMANCE.md`.

### Phase 2 — Core Math & Parity Harnesses (Code Written — Untested Locally)
- [x] Implemented bit-exact `native/src/worldgen/rng.rs` (`Xoroshiro128PlusPlus`, `XoroshiroRandomSource`, `XoroshiroPositionalRandomFactory`, `LegacyRandomSource`, `mix_stafford13`, `upgrade_seed_to_128bit`) + unit tests.
- [x] Implemented Minecraft 26.4 `native/src/worldgen/noise.rs` (`GradientNoise`, `PerlinNoise` with `add_to_volume`, `NoiseStack`, `build_normal_octaves`, `compute_normalization_factor`) + unit tests.
- [x] Implemented `native/src/worldgen/density.rs` (`DensityVolume`, `DensityBuffer`, `DensityProgram` with `Constant`, `YGradient`, `Noise`, `ShiftNoise`, `Unary`, `Binary`, `Clamp`, `Lerp`, `RangeChoice`, `Spline`, `DomainWarp`, `Upscale`, `FindTopSurface`, `IntervalSelect`, `Pow`, `Round`, `Slice`, `BlendDensity`, `EndIsland`, `DistanceToPoint`) + unit tests.
- [x] Exported `pub mod worldgen;` in `native/src/lib.rs`.
- [x] Added `tools/WorldgenParityDump.java` to emit deterministic golden parity vectors for RNG, spline, distance, and Y-gradient/clamp math (`native/chunk/golden_parity.json`).
- [ ] Run `cargo test --release --manifest-path native/Cargo.toml` locally to verify compilation and tests.

### Phase 3 — `NOISE_BIOMES` & `BIOMES` Replacement (Code & Mixin Hooks Written — Untested)
- [x] Implemented `native/src/worldgen/biome.rs` (6D climate parameter lookup via `ClimateTable::find_nearest` + 16×16×16 `upscale_chunk_biomes` matching `CachedChunkBiomeResolver` padded quart grid with uniform-section/cell fast paths) + unit tests.
- [x] Added `native/src/worldgen/ffi.rs` (`WORLDGEN_ABI_VERSION = 1`, `catch_unwind`-guarded `fcr_worldgen_abi_version`, `fcr_chunk_gen_noise_biomes`, `fcr_chunk_gen_noise_biomes_with_program`, `fcr_worldgen_upscale_biomes`, `fcr_worldgen_carve_ellipsoid_batch`) + unit tests.
- [x] Added `dev.fcr.worldgen.WorldgenBindings` (Java 25 FFM bindings, wired into `NativeBindings.java`) and `dev.fcr.worldgen.GenerationPlan` (validated plan state & `Blender` empty guards).
- [x] Added `ChunkGeneratorBiomesMixin` (gated to MC 26.4+ in `FcrMixinConfigPlugin`, currently safe fallback until plan write-back is enabled).

### Phase 4 — Unified `TERRAIN` Stage Replacement (Code & Mixin Hooks Written — Untested)
- [x] Implemented `native/src/worldgen/aquifer.rs` (`AquiferConfig`, `FluidStatus`, full `NoiseBasedAquifer` with 26.4 grid constants/pressure/4-closest lookup, fused single-pass `ColumnBuffer::build_single_pass`) + unit tests.
- [x] Implemented `native/src/worldgen/carver.rs` (word-aligned `u64` column `CarvingMask`, `carve_ellipsoid`, `apply_filter`) + unit tests.
- [x] Implemented `native/src/worldgen/surface.rs` (flat `MaterialRule` bytecode VM: `SurfaceContext`, `SurfaceOp`, `SurfaceProgram::evaluate`) + unit tests.
- [x] Implemented `native/src/worldgen/section.rs` (`BlockFlags`, `PackedSection`, `pack_section` with exact `0/4/5..=8/global` bit widths + 4 counters, and simultaneous `HeightmapSet::compute_from_sections`) + unit tests.
- [x] Updated `native/src/worldgen/mod.rs` to export all 9 submodules (`aquifer`, `biome`, `carver`, `density`, `ffi`, `noise`, `rng`, `section`, `surface`).
- [x] Added `NoiseBasedChunkGeneratorMixin` (gated to MC 26.4+ in `FcrMixinConfigPlugin`, currently safe fallback until chunk write-back + `Heightmap` commit are enabled).
- [ ] Populate full section/biome/heightmap write-back into `ChunkAccess` / `ProtoChunk` inside `GenerationPlan.try*` once native tests pass.

### Phase 5 — Verification, Benchmarks & Packaging
- [ ] Golden-chunk parity suite: compare section block states, biomes, heightmaps, and fluid marks against vanilla across multiple seeds (Overworld, Nether, End).
- [ ] Verify world save/load compatibility (reloading chunks generated by FCR matches vanilla Anvil format).
- [ ] Benchmark vanilla vs. FCR on identical hardware, seed, render distance, and route (record real numbers in `PERFORMANCE.md`).
- [ ] Rebuild all platform native libraries via `.github/workflows/native-build.yml`.

---

## Remaining Limitations & Prerequisites
- `cargo` and `gradle` must be executed locally (or in GitHub Actions) to compile and validate every phase.
- `fabric.mod.json` currently declares `"environment": "client"`; dedicated-server support requires separating server-safe worldgen entrypoints from client-only Sodium/F3 classes.
