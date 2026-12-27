# Research notes: Minecraft 26.4.1 renderer

Source inspected locally (read-only, never redistributed):
`C:\Users\Fluxenite\Downloads\aka\decompiled\net\minecraft\client\renderer`

## Pipeline overview

1. `LevelExtractor.extract` prepares the frame state. For every dirty visible section it creates a
   `RenderRegionCache` (one per extraction pass) and calls `createRegion`, which copies 27
   `SectionCopy` objects (3x3x3 sections) around the section.
2. `LevelRenderer.compileSections` schedules each dirty section on `SectionRenderDispatcher`
   (sync for player/nearby edits, async otherwise).
3. `SectionRenderDispatcher.runTask` polls `SectionTaskDynamicQueue`, acquires a
   `SectionBufferBuilderPack` from the pool, and runs a `CompileTask` or `ResortTransparencyTask`
   on the shared background executor. Each executed task re-submits the runner.
4. `CompileTask.doTask` calls `SectionCompiler.compile`:
   - builds `VisGraph` (opaque bitset), `ModelBlockRenderer`, `FluidRenderer`, per-layer lambdas;
   - loops 4096 block positions, tesselates fluid and block models into section buffers;
   - sorts translucent quads, resolves `VisGraph` to a `VisibilitySet`.
   - uploaded buffers go to `UberGpuBuffer` allocations; when the copy lock is held by the render
     thread, the worker spins on `Thread.onSpinWait()` until an upload frees space.
5. `SectionOcclusionGraph.update` runs a BFS over section faces (`runUpdates`) using
   `VisibilitySet.facesCanSeeEachother`, on a background task for full updates. Resulting visible
   sections are stored in an `Octree`.
6. `LevelExtractor.applyFrustum` walks the `Octree` with an offset frustum.
7. `LevelRenderer.extractSectionDrawGroups` iterates every visible section and all three
   `ChunkSectionLayer`s to build draw groups and section info uniforms.

## Bottlenecks found and what FCR does

| # | Location | Finding | FCR module |
|---|---|---|---|
| 1 | `chunk/SectionTaskDynamicQueue.poll` | Full list scan on every poll under `synchronized`. With n queued tasks that is O(n) per task, O(n^2) to drain. Also scans and removes cancelled tasks linearly, and `size()` is unsynchronized. | `scheduler.queue` (binary heap, lazy cancel, same quota rules, linear fallback) |
| 2 | `SectionRenderDispatcher` inner `CompileTask.doTask`, `ResortTransparencyTask.doTask` | `while (!success) { ... Thread.onSpinWait(); }` when the worker must wait for the render thread to upload buffers. Burns CPU on low-core machines. | `scheduler.spinBackoff` (spin 32 times, then park 50 us, never on render thread) |
| 3 | `SectionOcclusionGraph.offsetFrustum` | `new Frustum(frustum).offsetToFullyIncludeCameraCube(8)` allocates a copied `Frustum` (JOML matrix, plane data, vector) on every frustum update. | `visibility.frustumReuse` (thread-local scratch, same math) |
| 4 | `LevelExtractor.extract` | `new Frustum(cullFrustum).offset(-3.0f)` for particle culling allocates every frame. | `visibility.frustumReuse` |
| 5 | `chunk/VisGraph.resolve` / `floodFill` | Per connected component: `EnumSet`, `IntArrayFIFOQueue`, then `VisibilitySet.add` loops over all ordered direction pairs. `bitSet.get/set` helper calls per cell. | `visibility.visgraphFast` (primitive bitmask flood, no per-component allocation, verified equivalent) |
| 6 | `LevelRenderer.extractSectionDrawGroups` | `for (ChunkSectionLayer layer : ChunkSectionLayer.values())` inside the per-section loop clones a 3-element array for every visible section, every frame. | `chunk.layerArrayCache` (shared constant array) |
| 7 | `chunk/CompiledSectionMesh` | `getSectionDraw`, `isEmpty`, `hasTranslucentGeometry` use `EnumMap.get/containsKey` and are called 3x per visible section per frame from draw extraction. | `chunk.meshFastLookup` (array by ordinal + layer bitmask) |
| 8 | `chunk/SectionCopy` constructor | `ImmutableMap.copyOf(levelChunk.getBlockEntities())` for every copied section. One 3x3x3 region touches the same chunk up to 9 times, so the same map is copied repeatedly. | `memory.blockEntitySnapshot` (one snapshot per chunk per region epoch, bounded, identity keyed) |
| 9 | No built-in measurement | FPS, 1% low, compile time, task counts and GC deltas were not exposed by the mod pipeline. | `profiling` (frame hook, compile timing, `/fcr stats`, CSV benchmark) |

## Deliberately not changed

- GPU buffers, pipelines and upload scheduling (`UberGpuBuffer`, `StagedVertexBuffer`,
  `RenderPipelines`): owned by Minecraft, correctness-critical, and already batched.
- `SectionCompiler` block model / fluid tesselation: mod callbacks, lighting, block entities and
  custom geometry all pass through it. FCR only makes its visibility result cheaper.
- `Octree` traversal and `Frustum` math: already tight; changes would risk culling differences
  (portals, caves). Note `Octree` is also used by `OctreeDebugRenderer`, so branch visits are kept.
- Section update tracker, render region chunk-load waiting, and translucency resorting: behavior
  untouched.

## Sodium interaction

Sodium 0.9.4 (26.4) mixes into `LevelRenderer`, `LevelExtractor`, `ViewArea`, `RenderBuffers`,
`Frustum` and related classes and owns chunk compilation and terrain extraction. FCR therefore
does not apply its vanilla-pipeline mixins when Sodium (or another terrain renderer) is loaded
and the primary renderer toggle is OFF. When the toggle is ON and the Sodium-family takeover is
verified, FCr owns the pipeline and the overlapping Sodium terrain mixins are bypassed through
`sodium:options` / `embeddium:options`.
`frustumReuse` only redirects the constructor call inside `SectionOcclusionGraph` and `LevelExtractor`
using public `Frustum.set/offset` methods; `profiling` only reads timers. Both stay active.
