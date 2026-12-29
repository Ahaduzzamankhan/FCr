# FCR Native Chunk Generation — Architecture (`native/chunk/ARCHITECTURE.md`)

## Overview

The replacement pipeline keeps **Minecraft/Fabric** strictly as the lifecycle, registry, and world-integration shell while **Rust** owns all deterministic CPU-bound generation math for eligible `NoiseBasedChunkGenerator` dimensions.

```
World Load (Java, once per dimension)
  ├─ Detect compatibility (vanilla NoiseBasedChunkGenerator, supported AST nodes)
  ├─ Build compact u32 BlockState & Biome ID tables
  ├─ Serialize NoiseRouter + Aquifer.Config + MaterialRule AST + Climate tree
  └─ fcr_chunk_plan_create(plan_bytes) ──► Rust immutable Arc<GenerationPlan> (PlanHandle)

Chunk Stage Execution (Java → Rust, batched FFM, zero per-block calls)
  ├─ NOISE_BIOMES (4×4×4) ──► fcr_chunk_gen_noise_biomes(plan, chunk_x, chunk_z, out_buf)
  ├─ BIOMES (16×16×16)    ──► fcr_chunk_gen_biomes_upscale(plan, noise_biomes, seed, out_buf)
  └─ TERRAIN (16×H×16)    ──► fcr_chunk_gen_terrain(plan, req_buf, out_buf)
                                │
                                ├─ 1. Thread-local Arena borrow (zero heap churn)
                                ├─ 2. Density graph SIMD volume eval (finalDensity)
                                ├─ 3. 17×17 CarvingMask u64-column generation
                                ├─ 4. Fused Aquifer + NoiseColumn single pass
                                ├─ 5. MaterialRule bytecode VM + SurfaceExtensions
                                ├─ 6. Direct PalettedContainer bit-packing + section counts
                                └─ 7. Simultaneous 4-Heightmap + fluid-tick emission
                                       │
                                       ▼
Java Commit (bulk copy, no duplicate vanilla generation)
  ├─ Install packed LevelChunkSection[] (bypass per-block setBlockState)
  ├─ Copy precomputed FINAL_HEIGHTMAPS (skip Heightmap.primeHeightmaps rescan)
  └─ Enqueue fluid post-processing BlockPos list
```

## Module Layout (`native/chunk/` → `native/src/worldgen/`)

Planned Rust modules inside the existing `fcr_native` crate (zero new crates required unless profiling justifies splitting):

| Module | Responsibility |
|---|---|
| `rng.rs` | Bit-exact `Xoroshiro128++`, `LegacyRandomSource`, and `PositionalRandomFactory`. |
| `noise.rs` | Improved/Perlin, Simplex, Normal, Blended/Shift noises with optional SIMD lanes. |
| `density.rs` | Flat bytecode/DAG compiler and arena-backed volume evaluator (`DensityVolume`). |
| `aquifer.rs` | `NoiseBasedAquifer` with flat grid caches (no per-chunk `HashMap`). |
| `carver.rs` | Cave/canyon ellipsoid carving into column-aligned `u64` bitmasks. |
| `surface.rs` | `MaterialRule` bytecode VM + `ERODED_BADLANDS` / `FROZEN_OCEAN` extensions. |
| `biome.rs` | 6D climate parameter tree lookup (`NOISE_BIOMES` 4×4×4) & 16×16×16 biome upscale. |
| `section.rs` | Contiguous section writer, palette builder (0/4/5–8/global bits), block counters, heightmaps. |
| `arena.rs` | Thread-local reusable scratch buffers (`DensityBuffer`, `ColumnBuf`, `CarveMask`, palette scratch). |
| `plan.rs` | Immutable `GenerationPlan` deserialization, validation, and handle registry. |
| `ffi.rs` | `extern "C"` FFM ABI (batched, `catch_unwind`-guarded, explicit error codes). |

## Integration Strategy: Java FFM API

FCR already targets **Java 25** (`fabric.mod.json`: `"java": ">=25"`) and uses Java's **Foreign Function & Memory API (FFM)** (`NativeBindings.java`, `ABI_VERSION = 6`). Extending FFM is strictly better than adding JNI:
- Zero JNI header generation or `GetPrimitiveArrayCritical` GC-pinning overhead.
- Direct off-heap `Arena` / `MemorySegment` sharing between Java and Rust for batched input/output buffers.
- Consistent with FCR's existing cross-platform packaging (`windows-x86_64`, `linux-x86_64`, `linux-aarch64`, `macos-x86_64`, `macos-aarch64`).
- Thread ownership stays clear: Rust borrows a bounded worker pool for batch parallelism or executes inline on caller threads when `batch_size == 1`, preventing oversubscription with Sodium chunk meshing.

## Memory Layout & Zero-Copy Rules

1. **Contiguous Y-major columns for terrain**: `NoiseChunk` samples `DensityVolume` across `(16, height, 16)` with Y contiguous inside each `(x, z)` column so `findColumnMaxY` and `fillColumn` stream sequentially through L1 cache.
2. **Minecraft-exact section packing**: `PalettedContainer` indexing is `(y << 4 | z) << 4 | x` (X-contiguous inside each Z row, 16×16 horizontal slices). Rust writes into a flat `[u32; 4096]` scratch buffer per section, counts `nonEmpty`, `fluid`, `tickingBlock`, `tickingFluid` in one sweep, and emits the exact packed `u64[]` + palette table ready for Java bulk adoption.
3. **No per-block FFI**: One FFM call processes an entire chunk (or batch of chunks), transferring tens of kilobytes instead of ~98,304 calls per chunk.
4. **Bounded pooling**: All scratch buffers live in thread-local `RefCell<ChunkArena>` reused across chunks. On memory pressure or shutdown, arenas are dropped explicitly via plan/engine teardown.

## Safety & Fallback Contract

- Every `extern "C"` entrypoint wraps execution in `std::panic::catch_unwind` and returns a structured status code (`OK`, `ERR_UNSUPPORTED_PLAN`, `ERR_BAD_ARG`, `ERR_PANIC`, `ERR_ABI_MISMATCH`).
- If a dimension has unsupported custom nodes, non-empty `Blender`, `RetroGen`, or returns any non-`OK` status, Java **immediately routes that chunk to the original vanilla path** and logs a one-time diagnostic. No silent terrain approximation, no crashes, no duplicate execution.
