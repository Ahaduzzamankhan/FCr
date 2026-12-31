# FCR architecture (Sodium integration)

FCR is a client-side Fabric mod for Sodium on Minecraft **26.1, 26.1.2, 26.2, 26.3, 26.4 and 26.4.1** (Java 25), using any compatible Sodium **0.8.0+** build for the matching Minecraft version.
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
- `api.rs` — ABI 5 exports: `fcr_sched_*`, `fcr_section_should_skip`,
  `fcr_sort_translucent_quads`, `fcr_redstone_*`.
- `cpu.rs` — CPU-size-agnostic worker budget; Balanced reserves 25% (at least one core) for the
  render thread and integrated server.
- `gpu.rs` — fixed CPU-side upload/frame budget policy. Sodium still owns all GPU work.
- `memory.rs` — fixed native scratch accounting (visibility scratch plus redstone table).
- `redstone.rs` — optional bounded burst table for repeated dirty-section marks. It is tested
  through ABI 5 but not called on the Sodium scheduler hot path, so it adds no per-task overhead.
  It never changes redstone logic or tick order.
- `visibility.rs` — 4096-cell opaque bitset to 36-bit face mask.
- `scheduler.rs` — task priority, deduplication, re-key, batch polling, time-based backpressure.
- `frustum.rs`, `frame.rs`, `worker.rs`, `memory.rs`, `chunk.rs`, `section.rs` — kept reusable
  math/state/accounting helpers.

Removed Rust modules: `renderer.rs`, `gpu.rs`, `render_pass.rs`, `shaders.rs`,
`region_arena.rs`, and `mesh.rs`.

## Java integration points

- `SodiumChunkBuilderMixin` — caps Sodium's worker count to FCR's profile budget and tracks
  scheduled tasks. Does not alter Sodium rendering.
- `FcrSodiumConfigEntrypoint` — registers the only FCR settings page, inside Sodium's options
  GUI through `sodium:config_api_user`. The old standalone screen and its F8/pause/ModMenu/command
  entry points were removed. Sodium is a hard dependency in `fabric.mod.json`.
- `FcrDebugEntry` + `FcrDebugEntriesMixin` — register FCR lines as a normal Minecraft F3 debug
  entry, so they use vanilla's group, background, font scale and F3 toggle system.
- `SodiumDirectionalVisGraphMixin` + `SodiumBitArrayAccessor` — reads Sodium's compact opaque map,
  calls Rust once per rebuilt section, and rebuilds the four Sodium `VisibilitySet` buckets from
  the returned mask. Any mismatch falls back to Sodium's Java resolver.
- `SodiumRedstoneCoalescerMixin` — observes rebuild bursts with the small Java
  `RedstoneUpdateCoalescer`; never drops the final Sodium rebuild job. The Rust redstone table is
  an optional helper and is not invoked per task.
- `SodiumSortingTaskMixin` — records large sorting jobs; Sodium's sorter remains authoritative.
- `NativeEngine` / `NativeBindings` — slim FFM facade, ABI 5, Java fallback on any failure.
- `FcrRuntime`, `FcrConfig`, `FcrCommands`, `FcrBridge` — no renderer-ownership state and no
  standalone settings screen. Sodium toggles live under `optimization.sodium.*` and only in
  Sodium's options screen.
- `SodiumDirectionalVisGraphMixin` — restricts the Rust 36-bit mask to the correct Sodium bucket
  rows, so directional culling matches Sodium instead of over-drawing four full masks.
- `FcrDebugEntriesMixin` — registers the vanilla-style FCR F3 entry in every default profile.

Removed Java groups: the standalone renderer package, ownership/takeover package and helpers,
custom terrain shaders, primary renderer mixins, and vanilla-only replacement mixins.

## Validation

- `cargo test --manifest-path native/Cargo.toml`
- `cargo build --release --manifest-path native/Cargo.toml`
- Copy `native/target/release/fcr_native.dll` to `src/main/resources/native/windows-x86_64/`.
- `gradle test` and `gradle build`.

Benchmark comparison must use the same world, settings, hardware, and test path for Sodium alone
and Sodium + FCR. Do not report numbers that were not measured.

## Native connection and runtime diagnostics

Startup logs the required CFR block. The library path and platform come from the real load
(`NativeLibraryLoader`), the worker count and native bytes come from verified native calls on
the engine handle, and success lines are printed only after those calls succeed.

```
[CFR] Starting native engine initialization...
[CFR] Platform: WINDOWS_X86_64
[CFR] Native library: cfr_native.dll
[CFR] Native library loaded successfully.
[CFR] Native library path: C:\...\fcr\native\abi1\windows-x86_64\fcr_native.dll
[CFR] Native bridge (FFM downcalls, ABI 5) initialized successfully.
[CFR] Rust engine initialized successfully.
[CFR] Worker pool initialized: 4 workers.
[CFR] Input pipeline: READY
[CFR] Output pipeline: READY
[CFR] Sodium integration: ACTIVE
[CFR] CFR engine status: OPERATIONAL
```

Failure prints the error block with the real reason, then
`[CFR] CFR processing: DISABLED` and `[CFR] Sodium fallback: ACTIVE`.

Runtime metrics log at most once every 30 s and only when new chunk task counts changed:
`Chunks submitted`, `Chunks processed`, `Chunks delivered` (native visibility results returned
to Sodium/Java), `Pending jobs`, `Active workers`, `Average processing time`, and
`Stale results discarded: 0 (synchronous calls; no async result queue)`.

