# Haikalat Host

English | [简体中文](README.zh-CN.md)

**1.0-alpha** · Minecraft **1.21.1** · NeoForge **21.1.215** · Java **21**

Haikalat Host is a client-side rendering optimization mod that brings Haikalat to Minecraft. It batches compatible terrain draws while using vanilla section meshes, visibility lists, and materials. This reduces the work the render thread spends uploading section offsets, binding buffers, and issuing draw calls. [Haikalat on GitHub](https://github.com/KLjiana/haikalat)

## Installation and configuration

- Install the `mc1.21.1-neoforge` JAR in the **client** `mods` folder. It bundles Haikalat Core **0.28.2**; no separate Core JAR is needed. Use Minecraft 1.21.1, Java 21, and NeoForge 21.1.215 or newer in the 21.1 line. No server installation is required.
- The native path requires an OpenGL **4.6 core** context that meets Core's requirements. If it cannot be enabled, Host leaves vanilla rendering active and logs the reason. The startup flag `-Dhaikalathost.disableNativeRendering=true` also selects this fallback for diagnosis.
- Do **not** install Sodium alongside Host. The loader declares this combination incompatible. Sodium in a performance comparison runs alone in a separate instance.
- Use **Mods → Haikalat Host → Config** or edit `config/haikalathost-client.toml`. Terrain settings require a restart; `-Dhaikalathost.*` terrain switches override the file. `directUpload` requires `sharedLayout`; `sourceReuse` requires `multiDraw` (which also requires `sharedLayout`).

## Client benchmarks

The [release qualification log](docs/release-qualification.zh-CN.md) links results by exact JAR hash. The following historical benchmark uses an earlier `1.0-alpha` build, not the release candidate. It compares vanilla rendering, Sodium `0.6.13`, and Host in the same single-player world. We used a Core i7-12650H and an RTX 3050 Laptop GPU at 1280 × 720, with render and simulation distances set to 32 chunks. Each renderer ran once, with 17 seconds of sampling at a fixed camera position and 17 seconds during a full turn.

![Average FPS and median frame time (P50) for vanilla, Sodium, and Haikalat Host with a fixed camera and during a 360-degree turn](docs/benchmarks/2026-11-23/renderer-comparison-en.png)

- **Average FPS** measures rendering throughput. It is the retained frame count divided by the total duration in seconds. Higher FPS means more frames produced per second.
- **P50 frame time** is the median frame interval in milliseconds. Roughly half of the measured intervals are at or below this value. A lower P50 means shorter typical frame intervals.

| Camera | Renderer | Average FPS ↑ | P50 frame time ↓ | P95 frame time ↓ | P99 frame time ↓ |
| --- | --- | ---: | ---: | ---: | ---: |
| Fixed | Vanilla | 28.05 | 34.37 ms | 42.52 ms | 52.64 ms |
| Fixed | Sodium | 357.41 | 2.62 ms | 4.30 ms | 5.29 ms |
| Fixed | Host | **430.78** | **2.20 ms** | **3.46 ms** | **4.31 ms** |
| Turning | Vanilla | 25.78 | 37.51 ms | 50.53 ms | 55.66 ms |
| Turning | Sodium | 328.95 | 2.85 ms | **4.93 ms** | **6.34 ms** |
| Turning | Host | **373.99** | **2.30 ms** | 5.26 ms | 7.82 ms |

Host had the highest average FPS and the shortest median frame time in both scenes. Sodium recorded shorter P95 and P99 frame times during the turn.

**P95** and **P99** are the 95th and 99th percentiles. About 5% and 1% of the measured frame intervals exceed those thresholds, respectively. Lower values are better for both.

We measured frame time between consecutive completed buffer swaps and excluded intervals that crossed a sampling boundary. Across both scenes, the render thread used **34.440 ms/frame** of CPU time for vanilla, **2.765 ms/frame** for Sodium, and **2.168 ms/frame** for Host.

Benchmark data and test settings are in `docs/benchmarks/2026-11-23/`.

## Rendering optimizations

- **Terrain batching.** Host uses MixinExtras to hook into vanilla's `solid`, `cutout_mipped`, `cutout`, and `translucent` layers. It submits compatible sections through multi-draw indirect with shared vertex and index buffers and reuses draw plans across frames. Eligible batches of small, byte-identical opaque meshes use a single instanced draw through Haikalat's `InstancedMeshBatch`.
- **Section uploads.** Updates to an established stock section layout avoid the temporary VAO bind. Confirmed source storage can be reused within a bounded slack budget, so the copy to the draw arena no longer needs another size readback for those uploads. First-time layout setup, shared-index growth and unrecognized buffers keep the ordinary path.
- **Per-section fallback.** If a section cannot fit in the shared buffers, Host submits the preceding indirect batch, draws that section with the shared VAO, then continues batching. Translucent terrain keeps vanilla's section order and the sorted indices within each section. A resource pack replacement or a runtime shader variant without Host's batch inputs uses vanilla submission for that layer.
- **Empty layers and off-screen clouds.** Host records which layers contain geometry when a section is compiled and builds each layer's draw list in vanilla visibility order. It skips cloud draws when the vanilla cloud mesh is entirely outside the view frustum.
- **Frame compositing.** Host runs Minecraft's scene and UI draws in Haikalat's RenderGraph, submits the game's post-processing passes, and presents the main render target to the screen.

The earlier `d2cfee2a` build ran substantially faster than vanilla in the paired [32-chunk](docs/benchmarks/2026-11-29/fancy32-d2cfee2a.zh-CN.md) and [chunk-streaming](docs/benchmarks/2026-11-29/cold16-d2cfee2a.zh-CN.md) benchmarks, but did not consistently improve frame averages or tails over the previous Host. See the [upload optimization report](docs/benchmarks/2026-11-29/renderlevel-upload-optimization.zh-CN.md) for the `2dec3ad7` candidate, including cold-traversal P99 results, remaining sky spikes, and its own compatibility runs.

## Compatibility and known limits

- The qualification set is ImmediatelyFast, Entity Culling, Particle Rain, 3D Skin Layers, Not Enough Animations, Cobblemon, Eternal Starlight, Timeless and Classics Zero, Confluence, and Oritech. Each target and its dependencies are tested alone with Host before the combined run. An older build passing does not qualify a new JAR.
- The tested Confluence build shows placeholder Lunatic Cultist, clone, and Phantasm Dragon models even without Host. The ritual and fight are covered, not the finished models. The pinned combined mod set logs a Simple Bedrock Model parse error for `confluence:rainbow_expiration_ball.particle` with or without Host; this effect is not qualified.
- Multi-draw keeps GPU replicas of some vanilla buffers. On memory-constrained systems, try disabling `multiDraw`; if a rendering issue remains, try disabling `sharedLayout` and include the client log, GPU/driver, graphics mode, and mod list when reporting it.
- See the [release qualification log](docs/release-qualification.zh-CN.md) and [measured HUD handoff timings](docs/benchmarks/2026-11-29/notes.zh-CN.md).

## Mod rendering API

`RenderStage.AFTER_PARTICLES` runs after NeoForge's world particle event with the view, draw FBO and viewport captured at event entry. Fabulous graphics uses the particle color target and its copy of the scene depth. `RenderStage.HUD` runs after `RenderGuiEvent.Post` with the active orthographic projection. These handoffs run when the corresponding stage has a Host listener. Check `RenderStage.isAvailable()` before depending on a Host stage; keep the legacy drawing path for clients in vanilla fallback mode.

```java
RenderStage.AFTER_PARTICLES.register(context -> {
    Vec3 offset = worldPosition.subtract(context.view().origin());
    model.translation((float) offset.x, (float) offset.y, (float) offset.z);
    context.draw(mesh, shader, model, BlendMode.ALPHA, true);
});
```

Listeners in a pass share a read-only `RenderView`. The shader transforms vertices with `ProjMat * ViewMat * ModelMat`. Submission copies the model matrix's 16 floats into CPU frame storage, so the caller can immediately reuse its matrix. Draws across passes in the same frame can share the handle returned by `context.snapshotModel(model)`. Close the registration handle to unsubscribe.

At a handoff, Blaze3D drains the stage's earlier shared batches, runs the original event, then submits pending listener batches with the matrices active at consumption. Mods with private buffer sources finish their own batches at the appropriate stage. A Host listener can insert raw GL drawing with `context.externalGl(...)`, which executes earlier draws first. A shadow pipeline owner can invoke `RenderStage.SHADOW.render(view, target)` with its light-space view, FBO and viewport while its attachments are live.

## Terrain submission overhead

The off-screen benchmark draws 512 pre-baked terrain sections to a 640 × 360 framebuffer in a single OpenGL context. Each path warms up for 120 frames and measures 200 frames per round, with the path order rotating across four rounds. All three paths submit **16,384 triangles** per frame and pass RGBA and depth equality checks.

| Submission path | Submission wall time (ms/frame) ↓ | Time including batch completion (ms/frame) ↓ |
| --- | ---: | ---: |
| Vanilla per-section draws | 0.1643 | 0.1654 |
| Host per-section draws with a shared VAO | 0.1665 | 0.1673 |
| Host multi-draw indirect | **0.0366** | **0.0505** |

Multi-draw indirect reduced time including batch completion by about **69.5%** compared with vanilla in this scene. The shared-VAO path still issues a draw for each section and had similar overhead to vanilla. Timing starts after mesh upload. The submission column includes any time spent waiting in the driver. The completion column also includes the `glFinish` wait at the end of each measured batch.

Batching keeps GPU copies of the vanilla vertex buffers. The vertex arena grows on demand up to **256 MiB** by default, and the sorted-index arena has a **24 MiB** limit. Rebuilding, reusing, or unloading a section invalidates its copies. Host reclaims space from copies that go unused by batched draws for about two seconds. In two development runs with the same world and a 256 MiB vertex budget, no sections fell back with a fixed camera. During the turn, vertex arena fragmentation caused **4.02%–4.47%** of section draws to fall back, affecting **29.19%–34.74%** of batches.

## Build from source

Use JDK 21 and install the exact `com.kaleblangley:haikalat:0.28.2` artifact into your local Maven repository first; Host does not resolve Core from a public mirror. Run `./gradlew jar` (`.\gradlew.bat jar` on Windows), then find the client JAR in `build/libs`. The jar bundles Core but no test probes or third-party gameplay mods. The [test guide](test/README.md) covers the off-screen, lifecycle, and production-client checks.
