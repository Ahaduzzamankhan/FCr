# FCR — Fast Chunk Renderer Companion

FCR is a client-side Fabric companion for **Minecraft Java Edition 26.4.1** (Java 25) and
**Sodium 0.9.4**. Sodium remains the sole rendering engine. FCR accelerates CPU chunk preparation
with coarse Rust batch kernels and keeps a pure-Java fallback.

Source code: <https://github.com/Ahaduzzamankhan/FCr>

## What FCR does

- Chooses worker and memory budgets from the current CPU size and Java heap, with headroom for
  the render thread and integrated server.
- Offloads Sodium's `DirectionalVisGraph` occlusion BFS to Rust: one 512-byte opaque bitset in,
  one 36-bit face-visibility mask out.
- Tracks adaptive rebuild pacing, empty/opaque section skips, and redstone rebuild bursts.
- Provides a contiguous Rust translucent quad-index sorter for flat large batches and tests.
- Adds compact FCR lines through Minecraft's own F3 debug entry system, matching vanilla font
  size, background and toggle behavior.
- Falls back to the Java path when the native library is missing or a native call fails.

## What FCR does not do

- It does not replace Sodium or own terrain shaders, vertex formats, GPU buffers, or draw passes.
- It does not load without Sodium.
- It does not use a primary-renderer takeover, companion override jar, or renderer ownership.
- It does not replace or redesign the vanilla F3 screen.

## Configuration and GUI

Sodium is a required dependency; FCR does not load without Sodium 0.9.4 or newer. Settings live
only in Sodium's options screen as the **FCR** mod page, with Sodium's own widgets, colors and
search. The old standalone FCR screen, F8 key, pause button, ModMenu screen and `/fcr gui` command
were removed. Config is `config/fcr.properties`. Companion toggles include:

- `optimization.sodium.directionalVisGraph`
- `optimization.sodium.workerPacing`
- `optimization.sodium.redstoneCoalescing`
- `optimization.sodium.translucentSorting`

Commands: `/fcr status`, `/fcr stats`, `/fcr bench start`, `/fcr bench stop`.

## Build

```powershell
cargo test --manifest-path native/Cargo.toml
cargo build --release --manifest-path native/Cargo.toml
Copy-Item -Force native/target/release/fcr_native.dll src/main/resources/native/windows-x86_64/fcr_native.dll
gradle test
gradle build
```

Run the client with `gradle runClient` (Windows, Git Bash) or `gradle runClient` from PowerShell.

See `docs/ARCHITECTURE.md` and `docs/MIGRATION_PLAN.md` for module details and the migration record.
