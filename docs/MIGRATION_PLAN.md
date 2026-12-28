# FCR Sodium Companion Migration Plan

## Audit result
- FCR currently contains a full standalone renderer: Rust renderer/mesh/GPU modules, Java RenderPearl renderer classes, custom terrain shaders, primary-renderer ownership/takeover classes, and vanilla renderer-replacement mixins.
- The reusable core is already separate: visibility BFS, scheduling/pacing, coalescing, frustum math, profiling, config, GUI, native loader, and Java fallback.
- Sodium 0.9.4 is available as a compile-only dependency. Its relevant classes are `DirectionalVisGraph`, `ChunkBuilder`, `ChunkJobQueue`, and `ChunkBuilderSortingTask`.
- Sodium remains the sole renderer. No FCR renderer, shader, GPU buffer, or takeover code remains.

## Removed groups (after reference check)
1. Rust renderer modules: `renderer.rs`, `gpu.rs`, `render_pass.rs`, `shaders.rs`, `region_arena.rs`, `mesh.rs`.
2. Custom terrain shaders under `assets/fcr/shaders/`.
3. Java standalone renderer: `FcrNativeRenderer`, `FcrSectionCompiler`, `FcrSectionMesh`, `FcrShaderPipeline`, `FcrGpuProfile`.
4. Ownership/takeover layer: `FabricRendererTakeover`, `FcrRendererControl`, `OwnershipDecision`, `PrimaryTakeover`, `RendererOverrideJar`, `RendererOwnership`, `TakeoverReport`.
5. Renderer-replacement and vanilla-only mixins listed in the migration request.

## Kept and refactored
- Rust: compact ABI for visibility BFS, scheduler/pacing, skip pre-filter, and new `fcr_sort_translucent_quads` kernel.
- Java: `NativeBindings`/`NativeEngine` reduced to companion bindings; `FcrRuntime`, `FcrConfig`, GUI, commands, bridge, and mixin plugin no longer know about renderer ownership.
- Sodium hooks: worker-cap/pacing in `SodiumChunkBuilderMixin`; occlusion offload in new `SodiumDirectionalVisGraphMixin`; translucent-sort companion hook in new `SodiumSortingTaskMixin`.
- `SodiumTextureAtlasCompatMixin` is retained but gated off because Sodium's own atlas mixin is no longer bypassed.

## Verification
- Run `cargo test --manifest-path native/Cargo.toml`.
- Run `cargo build --release --manifest-path native/Cargo.toml`.
- Copy `native/target/release/fcr_native.dll` into `src/main/resources/native/windows-x86_64/`.
- Run `gradle test` and `gradle build`.
- Compare Sodium alone and Sodium + FCR using the same world, settings, hardware, and benchmark commands; report measured data only.
