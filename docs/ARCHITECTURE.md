# FCR architecture (primary Rust renderer)

Minecraft 26.4.1 uses the RenderPearl graphics API. FCR takes over the terrain rendering pipeline
only when **Use FCr as Primary Renderer** is ON and every ownership check passes.

## Ownership split

| Responsibility | Owner in primary mode | Notes |
|---|---|---|
| Chunk task queues, priority, dedup, quota, camera re-key | Rust `scheduler` | Native IDs mapped to Minecraft tasks in the scheduler mixin. Java heap scheduler is used only when the native renderer is unavailable outside primary mode. |
| Section model/fluid template registry | Rust `mesh` | Java extracts `BakedQuad` positions/UVs/material flags into primitive arrays and registers each block-state/fluid model once. |
| Section data + light/tint extraction | Java bridge | Minecraft block state, fluid state, light engine, biome tint and block-entity access cannot cross FFM. Data is copied into primitive arrays. |
| Section meshing, face culling, AO, smooth lighting, packing | Rust `mesh` | Produces Minecraft 26.4.1 terrain buffer format (32-byte face records, 128-byte baked-quad records, shared QUADS index order). |
| Section face visibility | Rust `visibility` | 36-bit face-pair mask from the mesher's solidity field. |
| Mesh storage and metadata | Rust `section` / `chunk` | Rust owns all vertex bytes and mesh handles; Java only holds an opaque handle in `FcrSectionMesh`. |
| Frustum culling, layer filtering, translucency sorting | Rust `frustum` / `renderer` / `render_pass` | Rust builds the ordered per-layer draw list for each frame. |
| GPU resource lifecycle and upload bytes | Rust `gpu` / `renderer` | Rust assigns resource IDs, queues create/destroy commands, keeps mesh bytes and marks resources ready after Java upload. |
| Terrain pipeline/layer selection | Rust `shaders` | Rust selects solid/cutout/translucent and translucent sort order; Java resolves that layer to Minecraft's compiled RenderPearl terrain pipeline. |
| Render passes, uniforms, draw submission | Java bridge executor | `RenderPass`, `GpuBuffer`, texture views and compiled pipelines are Minecraft Java objects that cannot cross FFM. Java replays the Rust draw list into the active pass on the render thread. |
| Frame lifecycle camera | Rust `frame` | Java frame hook passes the camera view-projection matrix and position; Rust updates frame state and draws. |
| Compatibility, ownership, config, GUI, Mixins | Java | Existing ownership/takeover logic and Sodium companion override are unchanged. |

## Native modules (`native/src`)

- `scheduler.rs` — task priority queues, identity deduplication, recompile quota, camera re-key.
- `chunk.rs` — section coordinate keys.
- `section.rs` — section mesh/layer container.
- `visibility.rs` — solidity-to-visibility mask resolver.
- `frustum.rs` — shared AABB frustum test wrapper.
- `mesh.rs` — model/fluid template registry and section mesher/serializer.
- `memory.rs` — native mesh memory accounting.
- `gpu.rs` — GPU resource command queue and readiness table.
- `shaders.rs` — terrain layer/pipeline selection.
- `render_pass.rs` — stable C draw-command layout.
- `renderer.rs` — resident sections, attach/detach, frustum culling, draw sorting.
- `frame.rs` — camera/frame state.
- `worker.rs` — worker-thread budget policy (the pool itself serves visibility batches).
- `api.rs` — stable C ABI 3 exports; `lib.rs` keeps the existing visibility pool and ABI 1/2 exports.

## FFM ABI 3

Java 25 FFM bindings (`NativeBindings`, `NativeEngine`) use primitive arrays and opaque handles
only. ABI 3 adds:

- scheduler: `fcr_sched_*`
- mesher/storage: `fcr_model_register`, `fcr_fluid_register`, `fcr_section_compile`,
  `fcr_mesh_layer_ptr`, `fcr_mesh_layer_len`, `fcr_mesh_destroy`, `fcr_mesh_visibility`,
  `fcr_mesh_quad_count`
- renderer: `fcr_renderer_begin_frame`, `fcr_renderer_attach`, `fcr_renderer_detach`,
  `fcr_renderer_gpu_command`, `fcr_renderer_gpu_ready`, `fcr_renderer_build_layer`,
  `fcr_renderer_draw`, `fcr_renderer_shutdown`, `fcr_renderer_stats`

ABI 1/2 libraries remain loadable for the legacy visibility/math paths. Ownership planning
requires an ABI 3 renderer; otherwise primary ownership is refused and the previous renderer
stays active.

## Primary-mode integration

- `CompileTaskPrimaryMixin` replaces vanilla `SectionCompiler` in primary mode. It extracts
  section data, compiles in Rust, installs `FcrSectionMesh`, attaches it to the Rust renderer and
  closes the previous mesh.
- `SectionRenderAccessor` installs the mesh on the vanilla `RenderSection`.
- `FcrSectionMesh` implements vanilla `SectionMesh`: it returns the Rust visibility mask for
  `facesCanSeeEachother`, the Rust layer/quad counts for empty/translucent queries, and the
  extracted block-entity list. Vanilla `getSectionDraw` stays null, so vanilla prepares no terrain
  draws for FCR-owned meshes.
- `ChunkSectionsToRenderPrimaryMixin` cancels `ChunkSectionsToRender.renderLayers` in primary mode
  and runs `FcrNativeRenderer.renderLayers`, which binds the same uniforms as vanilla and submits
  the Rust draw list. No vanilla terrain draw path remains active.
- `LevelRendererFrameMixin` sends the camera state to the Rust frame lifecycle at frame start,
  which also drains pending GPU commands.
- `SectionTaskDynamicQueueMixin` uses the Rust scheduler whenever ABI 3 is loaded; the Java heap
  and linear algorithms remain only as non-primary fallbacks.

## Exact Minecraft API limitation

RenderPearl's `RenderPass`, `CommandEncoder`, `GpuDevice`, `GpuBuffer`, `GpuTextureView`,
`GpuSampler`, `CompiledRenderPipeline` and `SpvModule` are Java interfaces implemented by
Minecraft's OpenGL/Vulkan backend and owned by the game thread. FFM cannot pass Java object
references, and creating an independent graphics context/device would violate Minecraft's
render-thread and state ownership. Therefore Java performs only the RenderPearl call execution
on the render thread. Rust owns resource identity/lifecycle, upload bytes, buffer format, pipeline
selection, draw decisions and ordering.

## Known primary-mode gaps

These are deliberate, documented gaps rather than Java fallbacks:

- Baked model templates are registered per block state with random seed 0, so position-seeded
  random model variants are not selected per block.
- Block face culling uses solid-neighbour checks; full `Block.shouldRenderFace` model-shape rules
  are not replicated.
- Fluid meshing uses each cell's own height and still texture (no flow-height averaging, flowing
  texture or overlay pass).
- Section upload fade visibility is fixed at 1.0.

## Validation

Automated checks: `cargo test --release` (19 Rust unit tests covering visibility, frustum,
scheduler, mesher buffer layout, fluid quads, renderer resource lifecycle and ABI functions) and
`gradle test` (Java tests including ABI 3 FFM scheduler/mesher/renderer round-trip, ownership
native-readiness fallback, existing takeover/config/module tests). In-game rendering is not
launched by automated work and must be tested manually.
