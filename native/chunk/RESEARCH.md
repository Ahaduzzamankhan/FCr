# FCR Native Chunk Generation — Source Research (`native/chunk/RESEARCH.md`)

> Grounded directly in the decompiled Minecraft **26.4** sources at:
> `C:\Users\Fluxenite\Documents\FCr\decompiled\net\minecraft\world\level\chunk`
> and `...\levelgen`. Every class name, record field, stage, and layout below was read from those files directly.

---

## 1. Relevant Minecraft Classes & Responsibilities

### 1.1 `net.minecraft.world.level.chunk`
| Class | Responsibility |
|---|---|
| `ChunkAccess` | Abstract base for `ProtoChunk`, `ImposterProtoChunk`, and `LevelChunk`. Holds sections, heightmaps, structure starts/references, carving/post-processing marks, light state, and biome palette collection. |
| `ProtoChunk` | Mutable in-progress chunk used from `EMPTY` through `SPAWN`. Also holds the temporary `NoiseBiomeChunk` (4×4×4 resolution) created at `NOISE_BIOMES` and dropped at `FEATURES`, plus `RetroGen` metadata. |
| `LevelChunk` | Finalized live-world chunk created at `FULL`. Replaces `ProtoChunk` inside `GenerationChunkHolder` via `ImposterProtoChunk`. |
| `LevelChunkSection` | 16×16×16 slice containing `PalettedContainer<BlockState> states`, `PalettedContainerRO<Holder<Biome>> biomes`, and 4 `short` counters (`nonEmptyBlockCount`, `fluidCount`, `tickingBlockCount`, `tickingFluidCount`). |
| `PalettedContainer<T>` | Volatile `Data<T>` triple of `(Configuration, BitStorage, Palette<T>)`, guarded by `ThreadingDetector`. Supports `SingleValuePalette`, `LinearPalette`, `HashMapPalette`, and `GlobalPalette`. |
| `Strategy<T>` | Defines bit widths and 3D linear indexing: `getIndex(x, y, z) = (y << bitsPerAxis | z) << bitsPerAxis | x`. **Note for 26.4:** `createForBlockStates` uses `bitsPerAxis = 4` (16³, 4,096 entries), `createForNoiseBiomes` uses `bitsPerAxis = 2` (4³, 64 entries), and `createForBiomes` uses `bitsPerAxis = 4` (16³, 4,096 entries). |
| `CarvingMask` | Implements `CarverOutput`. Flat `BitSet(256 * height)` indexed by `(z + (x << 4)) * height + (y - minY)`. Supports `applyFilter(Filter)` (used by `Blender`) and per-column view `Column`. |
| `ChunkGenerator` | Abstract generator owning `BiomeSource`, `featuresPerStep` (`FeatureSorter`), `createNoiseBiomes`, `createBiomes`, `createStructures`, `createReferences`, `applyBiomeDecoration`, `findNearestMapStructure`, and `spawnOriginalMobs`. |
| `status.ChunkStatus` | Registry of 11 ordered generation stages (`EMPTY` → `FULL`) plus `WORLDGEN_HEIGHTMAPS` / `FINAL_HEIGHTMAPS` sets and `ChunkType` (`PROTOCHUNK` / `LEVELCHUNK`). |
| `status.ChunkPyramid` | Defines `GENERATION_PYRAMID` and `LOADING_PYRAMID` task bindings, dependency radii, and `blockStateWriteRadius`. |
| `status.ChunkStatusTasks` | Static async task implementations for every stage in `ChunkPyramid`. |
| `storage.SerializableChunkData` / `RegionFile*` | Anvil region storage, compression, and NBT serialization (`IOWorker`, `RegionFileStorage`, `SectionStorage`, `EntityStorage`). |

### 1.2 `net.minecraft.world.level.levelgen`
| Class | Responsibility |
|---|---|
| `NoiseBasedChunkGenerator` | Primary vanilla generator. Creates `NoiseChunk`, runs `generateCarvingMask` (scanning `dx, dz ∈ [-8, 8]`), constructs `ChunkTerrainBuilder`, and executes `buildTerrain` on `Util.backgroundExecutor()`. |
| `NoiseRouter` | 8-field record in 26.4: `(temperature, vegetation, continents, erosion, depth, ridges, chunkSurfaceLevel, finalDensity)`. Note: aquifer noises are no longer top-level fields of `NoiseRouter`; they live in `Aquifer.Config`. |
| `NoiseChunk` | `AutoCloseable` per-chunk evaluation context. Acquires `DensityBufferPool` from `RandomState`, builds `SamplerContext` with caches, initializes `Aquifer`, samples `finalDensity` across the full `DensityVolume` into `ScopedDensityBuffer`, computes `columnMaxYs[16*16]`, and exposes a reusable `mutableColumn` (`NoiseColumn`) via `prepareColumn(x, z)`. |
| `NoiseColumn` | Reusable column buffer holding `BlockState[] blocks` (`null` = `SOLID`, `Blocks.AIR` = `AIR`, else fluid), `BitSet fluidUpdates`, `topIndexY`, `surfaceGradientX`, `surfaceGradientZ`. |
| `ChunkTerrainBuilder` | Acquires all `LevelChunkSection`s once, iterates `(x, z)` calling `noiseChunk.prepareColumn(x, z)`, handles `SurfaceExtensions` (`ERODED_BADLANDS`, `FROZEN_OCEAN`, `DEEP_FROZEN_OCEAN`), runs `fillColumn` with compiled `RuleEvaluator` (`MaterialRule`), applies `CarvingMask` + aquifer carve refill, and writes blocks with `section.setBlockState(..., false)`. |
| `Aquifer` (`NoiseBasedAquifer`) | Grid-spaced fluid/lava/barrier system (`X_SPACING=16`, `Y_SPACING=12`, `Z_SPACING=16`, `aquiferCache[]`, `aquiferLocationCache[]`, `Long2IntOpenHashMap surfaceLevelCache`). Skips sampling above `skipSamplingAboveY` derived from `maxSurfaceLevel`. |
| `densityfunction.*` | Compiled volume-sampling graph (`DensityFunctionCompiler`, `DensityBufferPool`, `DensityBufferArena`, `ScopedDensityBuffer`, `DensityVolume`, `CachingDensitySampler`, `DfRewriteRule`). Includes generators (`Constant`, `DistanceToPoint`, `EndIsland`, `Gradient`, `Noise`, `ShiftNoise`, `Simple`) and ops (`Binary`, `BlendDensity`, `Cache`, `Clamp`, `DomainWarp`, `FindTopSurface`, `IntervalSelect`, `Lerp`, `Pow`, `RangeChoice`, `Round`, `Slice`, `Spline`, `Unary`, `Upscale`). |

---

## 2. Complete Generation Execution Flow (Minecraft 26.4)

`ChunkPyramid.GENERATION_PYRAMID` executes these 11 stages in order:

| # | `ChunkStatus` | Dependencies (radius) | Write Radius | Task | Execution |
|---|---|---|---|---|---|
| 0 | `EMPTY` | — | — | passthrough | Allocates `ProtoChunk` |
| 1 | `STRUCTURE_STARTS` | — | — | `generateStructureStarts` | `ChunkGenerator.createStructures` |
| 2 | `STRUCTURE_REFERENCES` | `STRUCTURE_STARTS (8)` | — | `generateStructureReferences` | `ChunkGenerator.createReferences` |
| 3 | `NOISE_BIOMES` | `EMPTY (8)` | — | `generateNoiseBiomes` | Samples 4×4×4 climate & fills `NoiseBiomeChunk` |
| 4 | `BIOMES` | `NOISE_BIOMES (1)` | — | `upscaleBiomes` | Fills 16×16×16 biomes via `CachedChunkBiomeResolver` |
| 5 | `TERRAIN` | `STRUCTURE_STARTS (8)` | `0` | `buildTerrain` | Unified stage: `generateCarvingMask` + `NoiseChunk` + `ChunkTerrainBuilder.fillChunk` + `RetroGen` bedrock fix + `Heightmap.primeHeightmaps` |
| 6 | `FEATURES` | `STRUCTURE_STARTS (8)`, `TERRAIN (1)` | `1` | `generateFeatures` | Drops `NoiseBiomeChunk`, runs `applyBiomeDecoration`, `Blender.generateBorderTicks` |
| 7 | `INITIALIZE_LIGHT` | — | — | `initializeLight` | `ThreadedLevelLightEngine.initializeLight` |
| 8 | `LIGHT` | `INITIALIZE_LIGHT (1)` | — | `light` | `ThreadedLevelLightEngine.lightChunk` |
| 9 | `SPAWN` | `FEATURES (1)` | — | `generateSpawn` | `NaturalSpawner.spawnMobsForChunkGeneration` |
| 10 | `FULL` | — | — | `full` | Main-thread wrap into `LevelChunk`, entity load, block-entity & tick registration |

**Key architectural observation in 26.4:** Unlike older Minecraft versions (1.20/1.21), `NOISE`, `SURFACE`, and `CARVERS` have been **unified** into a single `TERRAIN` stage with `blockStateWriteRadius(0)`, and biomes are split into `NOISE_BIOMES` (4×4×4) followed by `BIOMES` (16×16×16 upscale).

---

## 3. Dependencies & Integration Points

1. **Java ↔ Rust boundary**: `NoiseBasedChunkGenerator.buildTerrain`, `ChunkGenerator.createNoiseBiomes`, and `ChunkGenerator.createBiomes` are clean `CompletableFuture.supplyAsync(...)` entrypoints with well-defined volume inputs (`DensityVolume`, seed/noise params, `CarvingMask`, `Aquifer.Config`).
2. **Thread execution**: Vanilla schedules these on `Util.backgroundExecutor().forName(...)`. On laptops/low-core CPUs, this competes directly with Sodium chunk meshing and the integrated server.
3. **Chunk write contract**: `TERRAIN` has `blockStateWriteRadius(0)`, meaning it mutates only the target chunk's own `LevelChunkSection[]`, `Heightmap`s, and post-processing marks — making it inherently data-parallel and safe to compute off-thread in Rust.
4. **Heightmap contract**: Immediately after `TERRAIN` fills sections, `ChunkStatusTasks.buildTerrain` runs `Heightmap.primeHeightmaps(chunk, FINAL_HEIGHTMAPS)` and copies `WORLD_SURFACE` → `WORLD_SURFACE_WG` and `OCEAN_FLOOR` → `OCEAN_FLOOR_WG`.

---

## 4. Performance Bottlenecks Identified

1. **Per-column redundant `Aquifer.computeSubstance` calls**: `NoiseChunk.findColumnMaxY` evaluates `aquifer.computeSubstance` top-down to find `columnMaxYs[x,z]`, and then `NoiseChunk.prepareColumn(x, z)` evaluates `aquifer.computeSubstance` **again** bottom-up from `0..=maxY` for every single non-skipped block!
2. **Per-block `LevelChunkSection.setBlockState` overhead**: Each write performs palette lookup (`idFor`), bit-storage update (`getAndSet`), 4 `short` counter updates (`nonEmptyBlockCount`, `tickingBlockCount`, `fluidCount`, `tickingFluidCount`), and fluid-state checks — even for large solid stone or air runs.
3. **`CarvingMask` 17×17 neighborhood scan**: `generateCarvingMask` loops `dx, dz ∈ [-8, 8]` (289 chunks) constructing a new `WorldgenRandom` and checking every carver start on every chunk's `TERRAIN` stage, writing into a flat `BitSet` (which is cache-unfriendly during Y-major column reads vs. Z/X traversal).
4. **Polymorphic `RuleEvaluator` / `DensityFunction` dispatch**: Even after `DensityFunctionCompiler` and `MaterialRule.compile`, Java evaluates virtual/megamorphic nodes and allocates intermediate structures (`ObjectOpenHashSet`, `Long2IntOpenHashMap`, `BitSet`, `BlockPos.MutableBlockPos`).
5. **Post-fill heightmap rescan**: `Heightmap.primeHeightmaps` walks the freshly filled chunk sections again immediately after `ChunkTerrainBuilder.fillChunk` already visited every `(x, y, z)` column.
6. **Memory churn & GC pressure**: `Aquifer.NoiseBasedAquifer` allocates `FluidStatus[]`, `long[]`, and `Long2IntOpenHashMap` per chunk; `NoiseChunk` allocates `int[256]` and `NoiseColumn` arrays per chunk.

---

## 5. Rust Migration Opportunities (High → Low ROI)

| Stage / Kernel | Feasibility | Expected Bottleneck Removed |
|---|---|---|
| **Density graph compiler & SIMD volume evaluator** (`finalDensity`, climate router) | High | Eliminates virtual dispatch, enables AVX2/SSE4.1/NEON 4–8 wide evaluation with arena buffers |
| **Noise generators** (Perlin / Improved / Normal / Simplex / Shift / Xoroshiro128++) | High | Zero-allocation SIMD noise octaves, exact bit-identical `Xoroshiro128++` / `LegacyRandomSource` |
| **Aquifer solver + single-pass column builder** | High | Fuses `findColumnMaxY` + `prepareColumn` into **one** pass with flat arrays (no `Long2IntOpenHashMap` per chunk) |
| **CarvingMask generator (17×17 neighborhood)** | High | Vectorized ellipsoid carving into word-aligned `u64` column bitmasks |
| **Surface / MaterialRule bytecode VM** | Medium-High | Compiles vanilla `MaterialRule` AST into flat stack/register bytecode with zero virtual calls |
| **Biome sampling (`NOISE_BIOMES` 4×4×4 & `BIOMES` 16×16×16 upscale)** | High | Batch-evaluates climate 6D space + KD/R-tree nearest-neighbor lookup |
| **Palette packing & `LevelChunkSection` + `Heightmap` emission** | High | Computes exact `nonEmpty`/`fluid`/`ticking` counts, packed `u64` `BitStorage`, and all 4 `FINAL_HEIGHTMAPS` **during generation** so Java skips rescans |
| **Structure placement math (`RandomSpread` / `ConcentricRings`)** | Medium | Fast batch candidate calculation; piece generation stays Java where NBT/templates/mods hook in |
| **Feature decoration (`applyBiomeDecoration`)** | Low (defer) | Heavy mod/block-entity/world-access coupling (`WorldGenRegion`, radius 1 writes) |

---

## 6. Java-Only Responsibilities

- Fabric bootstrap, Mixin injection, config/UI integration (Sodium Options page, F3 overlay).
- Minecraft `Registry` / `Holder<Biome>` / `BlockState` ID mapping (Java builds compact `u32` ID tables on world load and hands them to Rust).
- `ChunkStatus` lifecycle transitions, `GenerationChunkHolder`, `FULL` promotion to `LevelChunk`, entity & block-entity loading/registration.
- `WorldGenRegion` neighbor reads, `StructureTemplateManager` NBT templates, custom modded `ChunkGenerator` / `BiomeSource` / `WorldCarver` / `DensityFunction` / `Feature` implementations.
- `ThreadedLevelLightEngine` (unless later replaced independently).
- Native library loading (`NativeLibraryLoader`), FFM binding (`NativeBindings`), and graceful fallback to vanilla Java on any unsupported generator, datapack node, or native error.

---

## 7. Compatibility Risks

1. **Modded/custom `DensityFunction` or `MaterialRule` nodes**: Must be detected at AST compilation time on world load. If any node type is unrecognized or mod-registered, **do not silently approximate** — fall back to vanilla Java for that chunk/dimension.
2. **Floating-point determinism**: Vanilla uses `double` and `float` arithmetic in exact orders (`NoiseChunk` stores `float` in `ScopedDensityBuffer` while `Aquifer.computeSubstance` accepts `double`). Rust must match precision/rounding carefully and be validated against vanilla chunk snapshots for identical seeds.
3. **`Blender` and `RetroGen` worlds**: Upgrading old chunks attaches `Blender` alpha/offset samplers and `RetroGen` bedrock masks. First-generation path should bypass Rust and delegate to vanilla whenever `!blender.isEmpty()` or `retroGen != null`.
4. **Client vs. Server environment**: `fabric.mod.json` currently declares `"environment": "client"`. Singleplayer runs an integrated `ServerLevel`, so client-side works for singleplayer; dedicated server support requires changing to `"*"` (or separating client Sodium/F3 hooks cleanly).

---

## 8. Proposed Replacement Architecture

See [`ARCHITECTURE.md`](ARCHITECTURE.md) for the full design. At a high level:
1. **Compile once per world/dimension (Java → Rust)**: Serialize the 26.4 `NoiseRouter`, `Aquifer.Config`, `MaterialRule` AST, climate biome parameter tree, and compact `BlockState`/`Biome` numeric ID tables into a flat immutable binary plan registered inside Rust (`PlanHandle`).
2. **Replace `TERRAIN` / `NOISE_BIOMES` / `BIOMES` execution (zero duplicate vanilla work)**: For eligible vanilla dimensions (empty `Blender`, no `RetroGen`, all AST nodes supported), Java invokes a single batched FFM call per chunk (or batch of chunks) passing `(plan_handle, chunk_x, chunk_z, seed, carving_starts)`.
3. **Contiguous Rust output buffer**: Rust computes density → single-pass aquifer/column → carving → material rule bytecode → paletted section arrays + section block counts + 4 heightmaps + fluid post-processing list inside pooled thread-local arenas.
4. **Thin Java commit**: Java wraps the returned section arrays into `LevelChunkSection` instances via direct bulk copy (bypassing per-block `setBlockState` and skipping `Heightmap.primeHeightmaps`), marks fluid post-processing positions, and advances `ChunkStatus`.
