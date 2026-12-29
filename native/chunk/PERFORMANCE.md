# FCR Native Chunk Generation — Performance Notes (`native/chunk/PERFORMANCE.md`)

> **Measurement Status:** No native chunk-generation benchmarks have been executed yet. Do **not** cite 3× or any speedup figure until identical-hardware vanilla-vs-FCR runs are recorded here.

## Live-Wired Optimizations (Implemented — Untested Locally)

- **`native/src/worldgen/biome.rs` (`upscale_chunk_biomes`)**: uniform-chunk fast path (zero allocation and zero LCG fiddle math), `thread_local!` `FIDDLE_SCRATCH` buffer reuse, lazy `fiddle_ready` evaluation so uniform sections skip fiddle computation, slice `.iter().any(...)` uniformity checks, and `* 0.25` instead of `/ 4.0`.
- **`src/main/java/dev/fcr/worldgen/NativeBiomeResolver.java` (`createBiomes`)**: single-biome chunk fast path skips the Rust FFM call and returns a uniform-palette `PalettedContainer` directly; `ThreadLocal<Scratch>` reuses `paddedIds`, `outSections`, `palette`, and `lookup` across chunks on the same thread.
- **`src/main/java/dev/fcr/worldgen/RegistryPlanCompiler.java` (`buildTerrain`)**: exact-sized `ThreadLocal<TerrainScratch>` reuses `outBlocks`, `outCounters`, and `outHeightmaps` per worker thread.
- **`src/main/java/dev/fcr/worldgen/GenerationPlan.java` (`applyTerrainOutput`)**: skips `setBlockState` and `recalcBlockCounts()` for all-air sections and skips writing air (`id == 0`) cells inside mixed sections.

---

## Optimization Decisions (Grounded in 26.4 Source Audit)

1. **Fuse `findColumnMaxY` + `prepareColumn` into one pass**
   - *Vanilla issue*: `NoiseChunk.java` calls `aquifer.computeSubstance` top-down to compute `columnMaxYs[16*16]`, then calls `aquifer.computeSubstance` **again** bottom-up for `0..=maxY`.
   - *Rust design*: Compute the column density/substance once into a thread-local scratch array, tracking `topIndexY` and surface gradients simultaneously.

2. **Eliminate per-block `LevelChunkSection.setBlockState` & redundant `Heightmap.primeHeightmaps`**
   - *Vanilla issue*: `ChunkTerrainBuilder.setBlock` writes each block through `PalettedContainer.getAndSetUnchecked` + 4 `short` counter updates, and `ChunkStatusTasks.buildTerrain` then rescans the chunk for `FINAL_HEIGHTMAPS`.
   - *Rust design*: Fill flat `[u32; 4096]` section buffers, compute palette bits + section counters + all 4 `FINAL_HEIGHTMAPS` in a single tight pass, and emit packed `u64[]` directly for Java bulk adoption.

3. **SIMD volume sampling for `NoiseRouter` / `DensityFunction`**
   - *Vanilla issue*: Evaluates `finalDensity` and climate functions via Java graph objects.
   - *Rust design*: Compile the DAG into flat contiguous arrays and evaluate 4/8 lanes wide (SSE4.1/AVX2 on x86_64, NEON on aarch64) with zero heap allocations inside the loop.

4. **Flat `Aquifer` grid cache (no per-chunk `Long2IntOpenHashMap`)**
   - *Vanilla issue*: `NoiseBasedAquifer` allocates `FluidStatus[]`, `long[]`, and `Long2IntOpenHashMap surfaceLevelCache` per chunk.
   - *Rust design*: Replace with a bounded flat slice inside the thread-local `ChunkArena`.

5. **Bit-packed `CarvingMask` (word-aligned columns)**
   - *Vanilla issue*: `generateCarvingMask` scans 17×17 = 289 neighboring chunks with per-chunk `WorldgenRandom` allocations and writes into a flat `BitSet`.
   - *Rust design*: Precompute start chunks once, carve directly into column-aligned `u64` words.

6. **Thread-pool discipline (no oversubscription)**
   - *Design*: Share FCR's CPU-aware worker budget with chunk meshing rather than spawning an unbounded second pool alongside `Util.backgroundExecutor()` and Sodium workers.

7. **No GPU compute**
   - *Rationale*: Chunk generation is branchy, control-flow heavy (`MaterialRule`, `Aquifer`, `CarvingMask`, palette construction), and must stay decoupled from Sodium's GPU rendering pipeline.

---

## Benchmarking Plan (To Be Executed in Phase 5)

Compare **Vanilla** vs. **FCR Native Chunkgen** under identical conditions:
- Hardware, OS, JVM flags, memory allocation
- Same Minecraft version (`26.4.1`), seed, render distance, simulation distance, and mod list
- Fixed teleport/fly-through route generating strictly fresh (unvisited) chunks
- Metrics to record:
  - Chunks generated per second (throughput)
  - Median / P95 / P99 stage duration for `NOISE_BIOMES`, `BIOMES`, and `TERRAIN`
  - Frame-time 1% lows during exploration
  - CPU utilization & GC allocation rate (MB/s)
  - Peak RSS / RAM overhead
