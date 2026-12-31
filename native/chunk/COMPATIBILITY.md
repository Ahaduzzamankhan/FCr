# FCR Native Chunk Generation — Compatibility (`native/chunk/COMPATIBILITY.md`)

## Compatibility Matrix

| Feature / Scenario | Intended Behavior | Guard / Rule |
|---|---|---|
| **Vanilla Overworld / Nether / End** | Executed natively in Rust once phases 3–4 land | Verified against golden vanilla chunk snapshots per seed |
| **Same seed determinism** | Bit-identical `Xoroshiro128++` & `LegacyRandomSource` | Verified via cross-language RNG and noise parity tests |
| **Datapack `NoiseGeneratorSettings`** | Supported for vanilla `DensityFunction` / `MaterialRule` nodes; full custom datapack worldgen (including `domain_warp`) is opt-in through the experimental `worldgen.customDatapack.enabled` setting (default off) | AST validator compiles plan on world load; rejects unknown nodes cleanly and falls back to vanilla |
| **Custom modded `ChunkGenerator` / `BiomeSource`** | **Bypassed to vanilla/mod Java** | Check exact class identity (`NoiseBasedChunkGenerator.class`) before registering a plan |
| **Modded `DensityFunction` / `WorldCarver` / `MaterialRule`** | **Bypassed to vanilla/mod Java** | Never approximate unsupported custom nodes with vanilla defaults |
| **`Blender` (upgrading old worlds)** | **Bypassed to vanilla Java** | Checked per chunk (`!blender.isEmpty()`) |
| **`RetroGen` chunks** | **Bypassed to vanilla Java** | Checked per chunk (`protoChunk.getRetroGen() != null`) |
| **Existing generated chunks** | Never modified or regenerated | `LOADING_PYRAMID` does not invoke `NOISE_BIOMES`, `BIOMES`, or `TERRAIN` generation |
| **World save / load (Anvil NBT)** | 100% compatible | Java receives standard `LevelChunkSection` + `PalettedContainer` + `FINAL_HEIGHTMAPS` |
| **Sodium / Iris / FRAPI rendering** | Untouched | Chunk generation stays strictly CPU-side and independent of GPU/rendering |
| **Native library missing / ABI mismatch / panic** | Graceful Java fallback | `catch_unwind` + status code + one-time warning log; game keeps running |

## Client vs. Dedicated Server

Currently `src/main/resources/fabric.mod.json` declares `"environment": "client"`.
- **Singleplayer**: Covered because the integrated server runs inside the client JVM.
- **Dedicated server** (future step): Keep worldgen mixins and native bridge in a common entrypoint, and guard Sodium/F3/GUI classes inside the client entrypoint.

## Invariants That Must Never Be Violated

1. **No silent terrain divergence**: If a world uses any feature Rust cannot reproduce accurately, delegate to vanilla Java instead of producing altered terrain.
2. **No duplicate work**: When Rust handles a chunk stage, the vanilla task body must be skipped — never run both and discard one.
3. **No corruption of existing chunks**: Only `GENERATION_PYRAMID` stages may invoke FCR chunk generation.
