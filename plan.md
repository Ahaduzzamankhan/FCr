# FACP — FCR Architecture Plan

**FACP: Fast Adaptive Chunk Pipeline** — an independent FCR subsystem that optimizes *how*
Minecraft schedules and executes chunk generation, without touching *what* gets generated.

> Status: **planning only.** This document creates no code, runs no tests or benchmarks, and
> makes no performance claims. Every bottleneck below is either verified against the decompiled
> 26.4.1 sources in `decompiled/` or explicitly marked as a hypothesis to measure in Phase 0.

---

## 1. Decisions

### 1.1 C2ME must never become a factor (presence-safe stand-down)

FACP is an independent subsystem designed and validated against vanilla Minecraft
26.3.x / 26.4.x only — but its *presence-safety* is a hard requirement:

- **No integration with C2ME**: no C2ME APIs, no co-scheduling, no shared queues, no
  migration stages, and no development effort spent analyzing or adapting to C2ME.
- **Stand-down contract**: if C2ME is installed (Fabric mod ids `c2me-fabric` or `c2me`),
  FACP applies **zero** generation hooks (`FcrMixinConfigPlugin` gates every FACP generation
  mixin on `FabricBootstrap.c2meLoaded()`) and logs the stand-down once at startup. FCR's
  existing features (visibility offload, worker pacing, profiling, settings) are unaffected.
- **If C2ME is absent**, FACP behaves exactly as designed. Installing or removing C2ME never
  requires an FCR change, config change, or restart beyond a normal game restart.

In short: whether C2ME is in the game or not, FCR stays correct — with C2ME present it simply
leaves generation entirely alone.

### 1.2 Objective

Optimize the **execution** of Minecraft's original chunk-generation pipeline — scheduling,
execution order, worker utilization, and result integration — while Minecraft remains solely
responsible for generation algorithms and results (terrain, biomes, features, structures,
spawns, lighting).

### 1.3 Non-negotiable requirements

1. **Preserve vanilla results exactly** — same seeds, same settings, byte-identical chunks.
2. **Preserve generation algorithms** — no replacement of noise, biome, feature, structure,
   carver, aquifer, surface, or lighting logic, in Java or Rust.
3. **Minimize CPU/RAM overhead** — bounded queues, primitive keys, no per-task allocation on
   hot paths, hard caps on in-flight work.
4. **Minimize JNI/FFM calls and synchronization** — batch calls only; the existing
   "hold the engine lock across the call" pattern from `NativeEngine` applies.
5. **No render-thread starvation** — budgets reserve headroom for rendering and gameplay;
   scheduling adapts to measured frame time. (No claim of zero FPS impact is made anywhere.)
6. **No duplicate generation** — dedup is a correctness feature, not just an optimization.
7. **Bounded parallelism** — worker counts derive from the existing CPU budget policy
   (`native/src/cpu.rs`: Balanced reserves 25% of cores, min. 1; Maximum Speed all cores;
   Maximum Efficiency caller-thread only), never unbounded.
8. **Thread safety** — all shared state is lock-free (atomics/`LongAdder`-style, as in
   `SodiumChunkPacer`) or confined; holders/caches touched by multiple workers are synchronized.
9. **Windows, Linux, macOS** — the native side already ships all three (`src/main/resources/native/`).
10. **Java fallback everywhere** — every native operation has a Java path with identical
    semantics; any native failure degrades to vanilla scheduling, never to wrong results.

---

## 2. Current state (verified against this repository)

### 2.1 What exists today that FACP can reuse

| Component | Location | Reuse for FACP |
|---|---|---|
| Native scheduler (priority heaps, dedup, camera re-key, batch poll, frame-time backpressure) | `native/src/scheduler.rs`, exported via `NativeEngine.sched*` | Scoring/dedup core pattern; needs generation-specific extension (stage dependencies) |
| CPU budget policy | `native/src/cpu.rs` (`recommended_workers`, `cap_workers`) | Worker-pool sizing, unchanged |
| Frame pacer (EWMA frame time, per-frame task/upload budgets) | `src/main/java/dev/fcr/core/scheduler/SodiumChunkPacer.java` | Render-thread protection input |
| Burst coalescing table (primitive keys, zero-alloc) | `src/main/java/dev/fcr/core/scheduler/RedstoneUpdateCoalescer.java` | Pattern for bounded dedup tables |
| FFM bridge discipline (lock-held calls, generation-tagged engine, fallback on failure) | `src/main/java/dev/fcr/compatibility/nativebridge/NativeEngine.java`, `nativeengine/NativeBindings.java`, `NativeLibraryLoader.java` | Comms layer template |
| Config + profiles | `src/main/java/dev/fcr/config/FcrConfig.java`, `PerformanceProfile.java` | Feature switches, budgets |
| Profiling/benchmark recorder | `src/main/java/dev/fcr/core/profiling/BenchmarkRecorder.java` | Phase-0 measurement harness seed |
| Stonecutter multi-version build (26.3 / 26.4 / 26.4.1), one jar per version | `settings.gradle`, `versions/*/gradle.properties`, central `build.gradle` | Per-version dispatcher/stage tables |

### 2.2 Hard constraint discovered in audit

FCR is **client-only**: `src/main/resources/fabric.mod.json` declares
`"environment": "client"` and the sole entrypoint is `ClientModInitializer`
(`FcrMod.java`). Vanilla chunk generation runs on the (integrated) server thread pool.

- **Phase 1 scope is therefore singleplayer / integrated-server worlds only**, where a client
  mod can hook generation dispatch inside the same JVM.
- Dedicated-server support would require a separate server entrypoint and an environment
  decision. That is an explicit open decision (Section 9), **not** assumed by this plan.
- FACP must never require the mod on a dedicated server to join it (client-only loading keeps
  vanilla-server compatibility, same as today).

### 2.3 Vanilla pipeline (verified in `decompiled/` 26.4.1)

- `net/minecraft/world/level/chunk/status/ChunkPyramid.java` — generation is a fixed stage
  ladder with per-stage **requirements and radii**:
  `EMPTY → STRUCTURE_STARTS → STRUCTURE_REFERENCES (req STRUCTURE_STARTS r=8) →
  NOISE_BIOMES (req EMPTY r=8) → BIOMES (req NOISE_BIOMES r=1) →
  TERRAIN (req STRUCTURE_STARTS r=8) → FEATURES (req STRUCTURE_STARTS r=8, TERRAIN r=1,
  write radius 1) → INITIALIZE_LIGHT → LIGHT → SPAWN (req FEATURES r=1) → FULL`.
- `ChunkStatusTasks` (`.../chunk/status/ChunkStatusTasks.java`) — the actual stage work:
  structure starts/references, noise biomes, biome upscale, terrain build, features,
  light init/light, spawn. **FACP does not touch these.**
- `net/minecraft/server/level/ChunkGenerationTask.java` — one task per target chunk walks the
  ladder layer by layer (`runUntilWait`, `scheduleLayer` iterates the full
  `(2r+1)²` holder square per layer, e.g. 289 holders for r=8), acquiring a
  `StaticCache2D<GenerationChunkHolder>` claim over the accumulated radius and releasing it on
  cancellation/completion.
- `ChunkTaskDispatcher` + `ThrottlingChunkTaskDispatcher`
  (`.../server/level/ThrottlingChunkTaskDispatcher.java`) — priority queues per status level,
  capped by `maxChunksInExecution` (a `LongOpenHashSet` of in-flight chunk positions);
  `popTasks()` returns null while at cap.
- `DistanceManager` / tickets (`.../server/level/DistanceManager.java`) — ticket levels are
  the existing priority input from players.
- `ThreadedLevelLightEngine` — lighting runs on its own queue, fed by generation results.
- `GeneratingChunkMap` / `GenerationChunkHolder.applyStep` — per-holder step execution and
  future plumbing (`CompletableFuture<ChunkResult<ChunkAccess>>`).

---

## 3. Bottlenecks (verified mechanisms; impact = hypothesis until Phase 0)

| # | Bottleneck | Evidence | Impact hypothesis |
|---|---|---|---|
| B1 | **Layer fan-out churn**: each target chunk task expands into per-layer holder squares (r=8 ⇒ 289 holder lookups *per layer*), acquiring/releasing `StaticCache2D` claims even when neighbors already generated the step | `ChunkGenerationTask.scheduleLayer` loops; `applyStep` short-circuits completed steps | Holder/cache traffic and redundant scheduling attempts scale with view/simulation distance |
| B2 | **Coarse priority**: dispatch priority derives from ticket levels only; no look-direction, velocity, or stage-urgency weighting | `ChunkTaskDispatcher`/`ChunkTaskPriorityQueue` structure; tickets in `DistanceManager` | Chunks behind the player compete equally with chunks being approached |
| B3 | **Cancellation churn**: fast player movement marks tasks cancelled (`markForCancellation`); partially scheduled layers are abandoned and claims released, then re-acquired when tickets return | `ChunkGenerationTask` cancellation path | Wasted scheduling work under fast flight/teleports |
| B4 | **Fixed in-flight cap**: `ThrottlingChunkTaskDispatcher.maxChunksInExecution` is a static count, blind to stage cost (STRUCTURE_REFERENCES/FEATURES are far heavier than BIOMES) and to frame pressure | `ThrottlingChunkTaskDispatcher.popTasks` | Either starved workers on cheap stages or oversubscribed queues on heavy stages |
| B5 | **Executor sizing is static**: the generation executor is created once per server (passed into `ServerChunkCache`); size does not adapt to frame-time pressure or integrated-client render load | `ServerChunkCache` constructor takes a fixed `Executor` (creator not yet audited — Phase 0 task) | Render-thread contention in singleplayer when generation saturates all cores |
| B6 | **Light queue coupling**: `LIGHT` consumes generation throughput on a separate engine; bursts of completed chunks translate into light-work bursts competing with the next generation layer | `ThreadedLevelLightEngine` existence; `INITIALIZE_LIGHT/LIGHT` stages | Frame-time spikes exactly when new terrain pops in |

Phase 0 (Section 7) must confirm or refute B1–B6 with measurements before any Rust migration
is justified. If a bottleneck doesn't measure, its component is cut.

---

## 4. Target architecture

```
Minecraft server thread(s)                Integrated-server workers
┌──────────────────────────────┐         ┌───────────────────────────────┐
│ Vanilla Compatibility Layer  │  hooks  │ Vanilla stage tasks           │
│ (Java, dispatcher boundary)  │ ──────► │ ChunkStatusTasks (unchanged)  │
│  - ticket/task observation   │         │ Noise/biome/features/light    │
│  - result futures untouched  │         └───────────────────────────────┘
└──────────────┬───────────────┘
               │ batch FFM (submit scores / poll order), lock-held calls
┌──────────────▼───────────────┐
│ Rust Computation Engine      │
│  - Dependency-Aware Scheduler│  stage graph + radii (per-version table)
│  - Player-Aware Prioritization│ distance + velocity + stage urgency
│  - Adaptive Worker Pool      │ cpu.rs budgets + frame EWMA feedback
│  - Memory Management Engine  │ bounded primitive tables, dedup, caps
└──────────────────────────────┘
```

### 4.1 Vanilla Compatibility Layer (Java) — the only Java touchpoints

- Hooks live **only** at dispatch boundaries: task submission
  (`ChunkTaskDispatcher`/`ThrottlingChunkTaskDispatcher` neighborhood) and completion
  observation. Never inside stage algorithms (`ChunkStatusTasks`, noise, blending, carvers,
  aquifers, features, lighting engines).
- Every FACP hook is registered in the plugin's generation-hook set and is **never applied
  while C2ME is loaded** (Section 1.1 stand-down contract).
- It translates vanilla objects (chunk pos, target status, ticket level, player state) into
  primitive batches (`long` packed pos, `int` stage, `float` scores) — the same discipline as
  today's `NativeEngine` FFM calls. No Minecraft object ever enters Rust.
- Result integration is untouched: vanilla `CompletableFuture<ChunkResult<ChunkAccess>>`
  plumbing, holder claims, and cancellation semantics remain exactly vanilla. FACP influences
  **order and timing of dispatch only**, never payloads — this is the core correctness argument.

### 4.2 Rust Computation Engine

Extends the existing ABI (new versioned exports, backwards-compatible per project rules —
never break existing symbols). Responsibilities:

- **Priority scoring**: score = f(ticket level, distance, player velocity/look vector,
  stage cost class, age). Pure primitive math — ideal Rust work (no allocations, branch-light).
- **Dedup & cancellation bookkeeping**: packed-`long` keyed bounded tables (pattern exists:
  `scheduler.rs` `HashMap<u64, Pending>`, `RedstoneUpdateCoalescer` ring). Generation-tagged
  entries so stale results after cancellation are detected and dropped *before* dispatch.
- **Budget adaptation**: in-flight caps per stage-cost class, driven by frame EWMA fed from
  Java (`SodiumChunkPacer` pattern, existing `schedReportFrameTime` export).

Explicitly **not** in Rust: noise/biome/feature/structure generation math. Those need the full
Java registry/density-function machinery; reimplementing them would risk seed divergence for no
verified gain. (If Phase 0 later identifies a pure-math kernel with a measurable hotspot, it
gets its own justification row in Section 6 before any work.)

### 4.3 Dependency-Aware Task Scheduler

- Encodes the `ChunkPyramid` stage graph (stage order, requirement radii, write radii) as a
  per-Minecraft-version data table generated/verified against `decompiled/` at build time
  (Stonecutter per-version source set carries the table; 26.3/26.4/26.4.1 verified separately).
- Ensures a chunk's stage is only *scored for dispatch* when its pyramid requirements can be
  satisfied by already-scheduled work — eliminating B1-style redundant layer attempts where
  holders are already at/past the step.

### 4.4 Adaptive Worker Pool

- Sizing from existing `cpu.rs` budgets (profile + explicit cap), reserving render-thread
  headroom in Balanced — **but** applied to *dispatch concurrency* (in-flight caps per B4),
  not by resizing Java executor threads (thread pools are not resized safely at runtime;
  instead the dispatcher gate opens/closes — the same mechanism vanilla's
  `ThrottlingChunkTaskDispatcher` already uses).
- Frame-pressure feedback: if render frame EWMA rises, in-flight caps shrink (protect
  responsiveness); if frames are cheap, caps open toward the static maximum.

### 4.5 Memory Management Engine

- All scheduler state in bounded primitive tables sized from view/simulation distance caps;
  hard ceilings enforced in Rust (`u32` counts, saturating math — pattern exists in
  `scheduler.rs`/`gpu.rs`).
- Backpressure: at ceiling, new submissions are scored but not admitted (Java dispatcher
  falls back to vanilla queue order for the overflow) — memory stays O(cap), never O(world).
- No per-task Java allocation in the FACP path: packed `long` keys and reused batch buffers
  (existing `NativeBindings` ThreadLocal-buffer pattern).

### 4.6 Player-Aware Task Prioritization

- Inputs: ticket level (existing vanilla signal), chunk distance to nearest player,
  player velocity vector (look-ahead bias — chunks in the flight path score higher),
  stage urgency (later stages for already-close chunks outrank early stages for far ones).
- Re-keying on player movement reuses the existing `scheduler.rs` rekey mechanism
  (zero-alloc scratch swap) rather than rebuilding queues.

### 4.7 Java–Rust Communication Layer

- **Batch only**: submit scores for a tick's candidate set in one FFM call
  (`schedAdd`-style), poll ordered work in one call (`schedPollBatch`-style). No per-task
  calls on the server thread.
- **Lifetime**: calls run under the engine lock exactly like today's `NativeEngine` pacing
  calls (post-fix discipline): capture + call + failure handling are atomic w.r.t. engine
  destroy/recreate on world change.
- **Generations**: every engine incarnation increments a generation counter (pattern exists:
  `engineGeneration`); results tagged with an old generation are dropped Java-side.
- **Fallback**: any native failure → vanilla dispatcher order, identical semantics, logged once.

### 4.8 Safe Chunk Result Integration

- FACP never holds, copies, or transforms `ChunkAccess` payloads.
- Cancellation: vanilla `markForCancellation` remains authoritative; FACP's dedup tables are
  invalidated by generation++, and in-flight scores for cancelled positions are dropped on
  next poll (counted as stale-discards for diagnostics).
- Completion: measured (Phase 0+) via the existing future chain; FACP observes completion
  times for EWMA inputs but does not intercept results.

---

## 5. Correctness requirements (acceptance gates per phase)

1. **Seed parity**: same seed + settings + player path ⇒ identical block/biome/structure/light
   checksums per chunk vs vanilla (automated diff harness, Phase 1 gate).
2. **No lost final state**: every chunk that vanilla would eventually generate still does;
   FACP may reorder/delay but never drop a required stage (dedup only folds *duplicate
   scheduling intent*, with trailing-edge guarantee like the redstone coalescer's contract).
3. **Datapack/modded generators unaffected**: hooks sit at dispatcher level, above
   `ChunkGenerator` implementations — custom generators keep working untouched.
4. **Cancellation safety**: cancelled tasks never resurrect; stale-generation results discarded.
5. **Bounded resources**: queue/table sizes provably capped independent of world size/playtime.
6. **Platform parity**: Windows/Linux/macOS from the same Rust source (existing CI matrix).
7. **Version parity**: 26.3 / 26.4 / 26.4.1 each pass the seed-parity harness (dispatcher APIs
   verified per version against `decompiled/` at implementation time).

---

## 6. Component justification matrix

| Component | Bottleneck | Why Rust / why Java | Integration cost | Correctness requirements |
|---|---|---|---|---|
| Dispatcher-boundary hooks (Java) | B1–B4 observability | Java — must touch vanilla classes | Medium: find stable hook points per version | No behavior change in Java-only phase; futures untouched |
| Priority scoring core | B2, B4 | Rust — pure primitive math, zero-alloc, called per candidate set | Medium: new ABI exports + batch buffers | Deterministic scores; Java fallback identical ordering semantics (not bit-identical order — order is not part of correctness, results are) |
| Dedup/cancel tables | B1, B3 | Rust — bounded primitive tables, no GC pressure | Medium | Trailing-edge guarantee; generation-tagged invalidation |
| Stage-dependency gate | B1 | Rust table lookup per candidate | Low–Medium: per-version pyramid table | Table verified against `ChunkPyramid` per MC version |
| Adaptive in-flight caps | B4, B5, B6 | Rust — EWMA math already exists (`scheduler.rs`, `cpu.rs`) | Low: reuse exports | Caps only *delay* dispatch; vanilla queue remains fallback |
| Player-aware rekey | B2, B3 | Rust — existing rekey mechanism | Low | No stale-position dispatch after teleport (generation++ on world change) |
| Result integration | — | Java (vanilla, unchanged) | None | Seed-parity harness is the gate |
| Generation math (noise/features/structures) | — | **Not migrated** — needs full Java registries; correctness risk ≫ unverified gain | — | N/A (out of scope by decision) |

---

## 7. Roadmap

### Phase 0 — Measure (no behavior change)
- Instrument dispatcher boundaries (queue depth by ticket level, in-flight count vs cap,
  cancellation counts, layer-attempt counts per stage) using the existing profiler/recorder
  patterns; audit who sizes the generation executor (`ServerChunkCache` caller).
- Confirm/refute B1–B6 with numbers on the i5-6500/HD 530 baseline machine.
- **Exit:** bottleneck table updated with measured magnitudes; components without measured
  bottlenecks are cut from later phases.

### Phase 1 — Java-only scheduling (no native code)
- Dispatcher-boundary hooks; Java prototype scoring + dedup; adaptive in-flight gate.
- Seed-parity harness (Section 5.1) built and green vs vanilla.
- **Exit:** parity green; measured throughput/frame-pacing deltas recorded (no claims beyond data).

### Phase 2 — Rust scoring core
- Port scoring/dedup/gating to `scheduler.rs` extensions (new ABI exports, old ones kept),
  batch FFM per tick, lock-held calls, Java fallback per operation.
- **Exit:** parity harness still green; FFM call count per tick bounded (target: O(1) calls/tick).

### Phase 3 — Player-aware + adaptive polish
- Velocity look-ahead scoring, rekey-on-move, frame-pressure-driven caps.
- Config switches per feature (default-on only where Phase 1–2 data supports it).
- **Exit:** fast-flight and teleport scenarios show reduced cancellation churn vs Phase 1 baseline.

### Phase 4 — Hardening & release
- Per-version ports verified (26.3 / 26.4 / 26.4.1 seed parity each), long-session churn test,
  F3/stats surfaces updated, docs + Modrinth notes.
- **Exit:** all Section 5 gates green on all three versions and all three OSes (CI matrix).

---

## 8. Risks

- **Hook fragility**: dispatcher internals are not public API; per-version verification
  (Stonecutter) is mandatory, and hooks must fail open (vanilla order) when targets change.
- **Integrated-server threading**: client mod touching server dispatch must respect that the
  integrated server runs on its own threads — all FACP entry points are thread-confined or
  lock-held like `NativeEngine`.
- **Priority inversion**: aggressive prioritization can starve slow stages (STRUCTURE_REFERENCES
  at radius 8 gates everything downstream); aging terms in the score are required.
- **Measurement traps**: throughput gains that merely shift work into light propagation or the
  render thread are not gains — Phase 0/1 criteria include frame-time and light-queue metrics.

## 9. Open decisions (needed before Phase 1)

1. **Dedicated-server scope**: stay client-only (singleplayer/integrated only), or add a server
   entrypoint later? (Recommendation: client-only for Phases 0–2; revisit with data.)
2. **Default caps**: static `maxChunksInExecution` replacement values per profile — needs
   Phase 0 data.
3. **Score weights**: ticket vs distance vs velocity weights — tune from Phase 0 traces, not intuition.

---

*FACP is an independent FCR subsystem. It does not integrate with, depend on, support,
coexist with, analyze, or migrate from C2ME in any way.*
