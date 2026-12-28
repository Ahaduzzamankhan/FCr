# FCR architecture (Sodium companion)

FCR is a client-side Fabric companion for **Sodium 0.9.4** on Minecraft 26.4.1 (Java 25).
Sodium remains the primary and sole renderer: shaders, RenderPearl state, vertex formats, GPU
buffers, FRAPI, and Iris compatibility stay in Sodium. FCR accelerates CPU-side chunk preparation
with a small Rust batch library and a pure-Java fallback.

## Responsibility split

| Responsibility | Owner |
|---|---|
| Terrain shaders, GPU buffers, chunk meshing, draw submission, FRAPI, Iris | Sodium |
| Chunk worker budget, rebuild pacing | `SodiumChunkBuilderMixin` + `SodiumChunkPacer` + Rust scheduler |
| Rebuild coalescing observation | `SodiumRedstoneCoalescerMixin` + `RedstoneUpdateCoalescer` |
| Directional occlusion BFS | `SodiumDirectionalVisGraphMixin` -> Rust 4096-cell BFS |
| Translucent sorting | Sodium BSP/topological sorter stays authoritative; Rust contiguous index sorter is available for flat batch callers |
| Visibility fallback, config, GUI, profiling, commands | Java |

## Rust modules (`native/src`)

- `lib.rs` — engine handle, worker pool, ABI 1/2 visibility/math exports.
- `api.rs` — companion ABI 4 exports: `fcr_sched_*`, `fcr_section_should_skip`,
  `fcr_sort_translucent_quads`.
- `visibility.rs` — 4096-cell opaque bitset to 36-bit face mask.
- `scheduler.rs` — task priority, deduplication, re-key, batch polling, time-based backpressure.
- `frustum.rs`, `frame.rs`, `worker.rs`, `memory.rs`, `chunk.rs`, `section.rs` — kept reusable
  math/state/accounting helpers.

Removed Rust modules: `renderer.rs`, `gpu.rs`, `render_pass.rs`, `shaders.rs`,
`region_arena.rs`, and `mesh.rs`.

## Java integration points

- `SodiumChunkBuilderMixin` — caps Sodium's worker count to FCR's profile budget and tracks
  scheduled tasks. Does not alter Sodium rendering.
- `FcrSodiumConfigEntrypoint` — registers the FCR page in Sodium's options GUI through
  `sodium:config_api_user`, so the page uses Sodium's own style and controls. Sodium is a hard
  dependency in `fabric.mod.json`.
- `SodiumDirectionalVisGraphMixin` + `SodiumBitArrayAccessor` — reads Sodium's compact opaque map,
  calls Rust once per rebuilt section, and rebuilds the four Sodium `VisibilitySet` buckets from
  the returned mask. Any mismatch falls back to Sodium's Java resolver.
- `SodiumRedstoneCoalescerMixin` — observes rebuild bursts with `RedstoneUpdateCoalescer`; never
  drops the final Sodium rebuild job.
- `SodiumSortingTaskMixin` — records large sorting jobs; Sodium's sorter remains authoritative.
- `NativeEngine` / `NativeBindings` — slim FFM facade, ABI 4, Java fallback on any failure.
- `FcrRuntime`, `FcrConfig`, `FcrConfigScreen`, `FcrCommands`, `FcrBridge` — no renderer-ownership
  or takeover state. Companion toggles live under `optimization.sodium.*` and in the existing
  Sodium-style settings screen.
- `FcrDebugOverlayMixin` — optional minimal F3 companion lines; vanilla F3 is untouched.

Removed Java groups: the standalone renderer package, ownership/takeover package and helpers,
custom terrain shaders, primary renderer mixins, and vanilla-only replacement mixins.

## Validation

- `cargo test --manifest-path native/Cargo.toml`
- `cargo build --release --manifest-path native/Cargo.toml`
- Copy `native/target/release/fcr_native.dll` to `src/main/resources/native/windows-x86_64/`.
- `gradle test` and `gradle build`.

Benchmark comparison must use the same world, settings, hardware, and test path for Sodium alone
and Sodium + FCR. Do not report numbers that were not measured.
