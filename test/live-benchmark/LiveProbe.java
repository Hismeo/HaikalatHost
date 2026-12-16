package com.haikalat.check.performance;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.haikalat.benchmark.api.FrameSeries;
import net.minecraft.client.CameraType;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;

import java.io.IOException;
import java.lang.management.CompilationMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Properties;

/** Production-client probe. Sampling uses primitive buffers and never waits on the GPU mid-phase. */
@Mod("hostperf")
public final class LiveProbe {
    private static final long SECOND = 1_000_000_000L;
    private static final long WARMUP = Long.getLong("hostperf.warmup", 30L) * SECOND;
    private static final int WARMUP_FRAMES = Integer.getInteger("hostperf.warmupFrames", 2000);
    private static final long WARMUP_CHECK_PERIOD = 10 * SECOND;
    private static final long WORLD_SETTLE = 2 * SECOND;
    private static final int GPU_STRIDE = 8;
    private static final long DEADLINE = Long.getLong("hostperf.deadline", 300L) * SECOND;
    private static final long DURATION = Long.getLong("hostperf.duration", 20L) * SECOND;
    private static final int DISTANCE = Integer.getInteger("hostperf.distance", 16);
    private static final int WIDTH = Integer.getInteger("hostperf.width", 1280);
    private static final int HEIGHT = Integer.getInteger("hostperf.height", 720);
    private static final GraphicsStatus GRAPHICS = GraphicsStatus.valueOf(System.getProperty("hostperf.graphics", "FANCY"));
    private static final float YAW = Float.parseFloat(System.getProperty("hostperf.yaw", "80.85"));
    private static final float PITCH = Float.parseFloat(System.getProperty("hostperf.pitch", "38.25"));
    private static final boolean KEEP_WINDOW = Boolean.getBoolean("hostperf.keepWindow");
    private static final boolean HIDDEN = Boolean.getBoolean("hostperf.hidden");
    private static final boolean TRAVERSE = Boolean.getBoolean("hostperf.traverse");
    private static final int LIMIT = 1 << (TRAVERSE && (Integer.getInteger("hostperf.travelLegs", 1) > 4
            || Integer.getInteger("hostperf.travelSteps", 64) > 64) ? 20 : 18);
    private static final String[] PHASES = System.getProperty("hostperf.phases", TRAVERSE ? "traverse" : "fixed,turn").split(",");

    private static final long SOURCE = 1;
    private static final boolean ALLOW_UNFOCUSED = Boolean.getBoolean("hostperf.allowUnfocused");
    private static LiveProbe instance;
    private final SemanticsProbe semantics = Boolean.getBoolean("hostperf.verifySemantics") ? new SemanticsProbe() : null;
    private final FrameSeries intervals = new FrameSeries(SOURCE, 0, LIMIT);
    private final FrameSeries renders = new FrameSeries(SOURCE, 0, LIMIT);
    private final FrameSeries levels = new FrameSeries(SOURCE, 0, LIMIT);
    private final FrameSeries gpu = new FrameSeries(SOURCE, 0, LIMIT);
    private final TerrainTimings terrain = Boolean.getBoolean("hostperf.terrainTiming") ? new TerrainTimings() : null;
    private long levelStart, levelNs;
    private final int[] ends = new int[PHASES.length];
    private final Properties info = new Properties();
    private final int fullViewChunks = semantics != null || TRAVERSE ? fullViewChunks() : 0;
    private final TraversalFixture traversal = TRAVERSE ? new TraversalFixture(fullViewChunks) : null;
    private final MixedFixture mixed = Boolean.getBoolean("hostperf.mixed") ? new MixedFixture() : null;
    private final QuadCapture capture = Boolean.getBoolean("hostperf.captureQuads") ? new QuadCapture() : null;
    private final FrustumCapture frusta = Boolean.getBoolean("hostperf.captureFrustum") ? new FrustumCapture() : null;
    private final LayerCapture layers = Boolean.getBoolean("hostperf.captureLayers") ? new LayerCapture() : null;
    private final FaceCapture faces = Boolean.getBoolean("hostperf.captureFaces") ? new FaceCapture() : null;
    private final DenseFixture dense = Boolean.getBoolean("hostperf.dense") ? new DenseFixture() : null;
    private double motionMin, motionMax;
    private final StringBuilder checkpoints = new StringBuilder(
            "phase,elapsed_ns,focused,loaded_chunks,rendered_sections,upload_queue_empty,route_step,client_chunk_loads,client_chunk_unloads\n");
    private final StringBuilder warmupChecks = new StringBuilder(
            "phase,elapsed_ns,frames,window_ns,window_frames,compiler_ms,sections_ready,focused,loaded_chunks,chunks_stable_ns\n");
    private final CompilationMXBean compilation = ManagementFactory.getCompilationMXBean();
    private long warmStart, warmStartEpochMs, warmCheck, warmJit;
    private int warmFrames, warmCheckpointFrames;
    private final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final com.sun.management.ThreadMXBean allocations = threads instanceof com.sun.management.ThreadMXBean bean ? bean : null;
    private final long startup = System.nanoTime();
    private long stableSince, phaseStart, previousSwap, nextCheck, threadStart, allocatedStart, renderStart, renderNs;
    private int phase, count, warmChunks = -1;
    private long semanticSections;
    private volatile int excludedMobs;
    private volatile boolean prepared;
    private volatile RuntimeException preparationFailure;
    private boolean configured, done, requestedSemanticRefresh;
    private Vec3 station;
    private Timers timers;

    public LiveProbe() {
        instance = this;
        NeoForge.EVENT_BUS.addListener(this::beginRender);
        NeoForge.EVENT_BUS.addListener(this::endRender);
        if (semantics != null) {
            NeoForge.EVENT_BUS.addListener(semantics::stage);
            NeoForge.EVENT_BUS.addListener(this::freezeTerrain);
            NeoForge.EVENT_BUS.addListener(this::excludeMobileActors);
        }
    }

    // Only the disposable terrain reference worlds. A one-off radius sweep can miss
    // mobs in chunks that load later, especially when the captured camera crosses a cell.
    private void excludeMobileActors(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof Mob) {
            event.setCanceled(true);
            excludedMobs++;
        }
    }

    private void freezeTerrain(ServerAboutToStartEvent event) {
        // Sheep can eat grass outside the cleared area even with random ticks off. Freeze
        // both causes of mesh changes before the first tick, in pixel-test copies only.
        var rules = event.getServer().getWorldData().getGameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_RANDOMTICKING).set(0, null);
        rules.getRule(GameRules.RULE_MOBGRIEFING).set(false, null);
    }

    public static void swapped(Window window) {
        if (instance != null && !instance.done) instance.onSwap(window);
    }

    public static void sharedDraw(com.mojang.blaze3d.vertex.MeshData mesh) {
        if (instance != null && instance.semantics != null) instance.semantics.draw(mesh);
    }

    public static void uploadedIndices(com.mojang.blaze3d.vertex.VertexBuffer buffer) {
        if (instance != null && instance.semantics != null) instance.semantics.uploadedIndices(buffer);
    }

    public static FrustumCapture frustumCapture() {
        LiveProbe probe = instance;
        return probe != null && probe.phaseStart != 0 && !probe.done ? probe.frusta : null;
    }

    public static void captureFaces(MeshData mesh) {
        LiveProbe probe = instance;
        if (probe != null && probe.faces != null && probe.phaseStart != 0 && !probe.done) probe.faces.upload(mesh);
    }

    public static void captureOrder(Object source, MeshData mesh, MeshData.SortState sorted, VertexSorting sorting) {
        LiveProbe probe = instance;
        if (probe != null && probe.capture != null && probe.phaseStart != 0 && !probe.done) {
            probe.capture.observe(source, mesh, sorted, sorting);
        }
    }

    private void beginRender(RenderFrameEvent.Pre event) {
        if (phaseStart == 0 || done) return;
        renderStart = System.nanoTime();
        if (timers == null) gpu.mark(SOURCE, count, FrameSeries.Status.NOT_REQUESTED);
        else if (count % GPU_STRIDE != 0) gpu.mark(SOURCE, count, FrameSeries.Status.NOT_REQUESTED);
        else if (!timers.begin(count)) gpu.mark(SOURCE, count, FrameSeries.Status.SKIPPED);
    }

    private void endRender(RenderFrameEvent.Post event) {
        if (phaseStart == 0 || done) return;
        renderNs = System.nanoTime() - renderStart;
        if (timers != null) timers.end();
    }

    public static void levelStart() {
        LiveProbe probe = instance;
        if (probe != null && probe.phaseStart != 0 && !probe.done) probe.levelStart = System.nanoTime();
    }

    public static void levelEnd() {
        LiveProbe probe = instance;
        if (probe != null && probe.levelStart != 0) {
            probe.levelNs += System.nanoTime() - probe.levelStart;
            probe.levelStart = 0;
        }
    }

    public static void terrainStart(RenderType layer) {
        LiveProbe probe = instance;
        if (probe != null && probe.terrain != null && probe.phaseStart != 0 && !probe.done) probe.terrain.start(layer);
    }

    public static void terrainEnd(RenderType layer) {
        LiveProbe probe = instance;
        if (probe != null && probe.terrain != null && probe.phaseStart != 0 && !probe.done) probe.terrain.end(layer);
    }

    public enum Preparation {
        SETUP_RENDER, APPLY_FRUSTUM, COMPILE_SECTIONS, SECTION_UPLOADS,
        SKY, SKY_FIRST_BIND, CLOUDS, ENTITY_DRAWS, VBO_BIND, VBO_UPLOAD, SHADER_APPLY,
        PARTICLES, HUD, GUI_FLUSH, QUAD_SORT, BASE_MODEL, ENTITY_LAYERS, ITEM_MODELS,
        CLIENT_TASKS, CLIENT_TICKS, FRAME_CLEAR, SCREEN_BLIT, DISPLAY, SWAP_BUFFERS, CHUNK_RECEIVE, CHUNK_DROP
    }

    public static void terrainPreparation(Preparation stage, boolean begin) {
        LiveProbe probe = instance;
        if (probe != null && probe.terrain != null && probe.phaseStart != 0 && !probe.done) {
            probe.terrain.preparation(stage, begin);
        }
    }

    private void onSwap(Window window) {
        long now = System.nanoTime();
        Minecraft game = Minecraft.getInstance();
        if (game == null || !game.isRunning()) return;
        try {
            if (now - startup >= DEADLINE) throw new IllegalStateException("No complete benchmark within " + DEADLINE / SECOND
                    + " seconds" + (semantics == null ? "" : ": " + semanticStatus(game, now)));
            if (semantics != null) {
                checkSemantics(game, window, now);
                return;
            }
            if (!ready(game)) {
                require(phaseStart == 0, "World or screen changed during sampling");
                warmStart = 0;
                return;
            }
            if (!configured) configure(game, window);
            if (preparationFailure != null) throw new IllegalStateException("Fixture setup failed", preparationFailure);
            if (!prepared) return;
            if (phaseStart == 0) {
                if (dense != null && !dense.ready(game, station)
                        || traversal != null && !traversal.atOrigin(game)
                        || mixed != null && game.player.position().distanceToSqr(station) > 0.04) {
                    warmStart = 0;
                    return;
                }
                if (mixed != null) mixed.verifyQuads(game, info);
                if (!warm(game, now)) return;
                setCamera(game, YAW);
                validate(game, window);
                RendererEvidence.verify(info);
                if (VertexInventory.TRAVEL) VertexInventory.capture(game, "start");
                startPhase();
                if (traversal != null) traversal.start();
                return;
            }
            require(count < LIMIT, "Frame buffer exhausted");
            require(renderNs > 0, "Missing game render span");
            require(ALLOW_UNFOCUSED || game.isWindowActive(), "Game lost focus during sampling");
            require(levelNs > 0, "Missing LevelRenderer span");
            intervals.record(SOURCE, count, now - previousSwap);
            renders.record(SOURCE, count, renderNs);
            levels.record(SOURCE, count, levelNs);
            if (terrain != null) terrain.frame(count);
            levelNs = 0;
            count++;
            previousSwap = now;
            renderNs = 0;
            if (traversal != null) traversal.recordRenderedStep(game, now, phaseStart);
            if (layers != null) layers.frame(game.levelRenderer);
            if (now >= nextCheck) {
                validate(game, window);
                checkpoints.append(PHASES[phase]).append(',').append(now - phaseStart).append(',')
                        .append(game.isWindowActive()).append(',').append(game.level.getChunkSource().getLoadedChunksCount()).append(',')
                        .append(game.levelRenderer.countRenderedSections()).append(',').append(game.levelRenderer.hasRenderedAllSections()).append(',')
                        .append(traversal == null ? 0 : traversal.renderedSteps()).append(',').append(traversal == null ? 0 : traversal.loads())
                        .append(',').append(traversal == null ? 0 : traversal.unloads()).append('\n');
                nextCheck = now + SECOND;
            }
            if (traversal == null ? now - phaseStart >= DURATION : traversal.complete(now)) {
                stopPhase(now);
                if (traversal != null) traversal.finish(info);
                if (phase == PHASES.length) { finish(game); return; }
                screenshot(game, "fixed.png");
                // Exclude phase-boundary work and GPU query reads from both frame distributions.
                phaseStart = 0;
                warmStart = 0;
            }
            float yaw = phaseStart != 0 && turning() ? YAW + 360.0f * (now - phaseStart) / DURATION : YAW;
            setCamera(game, yaw);
        } catch (Exception | AssertionError failure) {
            done = true;
            failure.printStackTrace();
            try { Files.writeString(Path.of("failure.txt"), failure.toString()); }
            catch (IOException io) { failure.addSuppressed(io); }
            finally { if (!KEEP_WINDOW) game.stop(); }
        }
    }

    private boolean warm(Minecraft game, long now) {
        int loaded = game.level.getChunkSource().getLoadedChunksCount();
        int minChunks = TRAVERSE ? fullViewChunks : (2 * DISTANCE + 1) * (2 * DISTANCE + 1) * 2 / 3;
        boolean sectionsReady = game.levelRenderer.hasRenderedAllSections();
        boolean focused = game.isWindowActive();
        if (loaded != warmChunks) {
            stableSince = now;
            warmChunks = loaded;
        }
        long chunksStable = now - stableSince;
        if (loaded < minChunks || (!ALLOW_UNFOCUSED && !focused)) {
            if (warmStart != 0) System.out.printf("HOSTPERF WARMUP RESET %s (focused=%b, chunks=%d)%n",
                    PHASES[phase], focused, loaded);
            warmStart = 0;
            return false;
        }
        if (warmStart == 0) {
            if (!sectionsReady || chunksStable < WORLD_SETTLE) return false;
            warmStart = warmCheck = now;
            warmStartEpochMs = System.currentTimeMillis();
            warmFrames = warmCheckpointFrames = 0;
            warmJit = compilerTime();
            System.out.println("HOSTPERF WARMUP " + PHASES[phase]);
        } else {
            warmFrames++;
        }
        long elapsed = now - warmStart;
        // Turning exercises frustum rebuilds at the same angular speed as the scored phase.
        float turn = turning() ? 360.0f * (elapsed % DURATION) / DURATION : 0;
        setCamera(game, YAW + turn);
        boolean complete = elapsed >= WARMUP && warmFrames >= WARMUP_FRAMES && sectionsReady && chunksStable >= WORLD_SETTLE;
        if (complete || now - warmCheck >= WARMUP_CHECK_PERIOD) {
            long jit = compilerTime();
            warmupChecks.append(PHASES[phase]).append(',').append(elapsed).append(',').append(warmFrames)
                    .append(',').append(now - warmCheck).append(',').append(warmFrames - warmCheckpointFrames)
                    .append(',').append(jit < 0 ? -1 : jit - warmJit).append(',').append(sectionsReady)
                    .append(',').append(focused).append(',').append(loaded).append(',').append(chunksStable).append('\n');
            System.out.printf(java.util.Locale.ROOT,
                    "HOSTPERF WARMUP %s %.1fs %d frames, last %.1ffps, compiler %dms, ready=%b, chunks=%d%n",
                    PHASES[phase], (double) elapsed / SECOND, warmFrames,
                    (double) (warmFrames - warmCheckpointFrames) * SECOND / (now - warmCheck),
                    jit < 0 ? -1 : jit - warmJit, sectionsReady, loaded);
            warmCheck = now;
            warmCheckpointFrames = warmFrames;
            warmJit = jit;
        }
        if (complete) {
            info.setProperty(PHASES[phase] + ".warmup_start_epoch_ms", Long.toString(warmStartEpochMs));
            info.setProperty(PHASES[phase] + ".warmup_end_epoch_ms", Long.toString(System.currentTimeMillis()));
            info.setProperty(PHASES[phase] + ".warmup_ns", Long.toString(elapsed));
            info.setProperty(PHASES[phase] + ".warmup_frames", Integer.toString(warmFrames));
            System.out.printf(java.util.Locale.ROOT, "HOSTPERF WARMUP COMPLETE %s %.3fs %d frames%n",
                    PHASES[phase], (double) elapsed / SECOND, warmFrames);
        }
        return complete;
    }

    private boolean turning() { return PHASES[phase].equals("turn"); }

    public static double cameraOffset() {
        LiveProbe probe = instance;
        if (probe == null || probe.done) return 0.0;
        if (probe.semantics != null) return probe.semantics.captureOffset();
        if (probe.warmStart == 0) return 0.0;
        long origin = probe.phaseStart == 0 ? probe.warmStart : probe.phaseStart;
        double offset = 0.375 * Math.sin((System.nanoTime() - origin) * Math.PI / SECOND);
        if (probe.phaseStart != 0) {
            probe.motionMin = Math.min(probe.motionMin, offset);
            probe.motionMax = Math.max(probe.motionMax, offset);
        }
        return offset;
    }

    private long compilerTime() {
        return compilation != null && compilation.isCompilationTimeMonitoringSupported()
                ? compilation.getTotalCompilationTime() : -1;
    }

    private static void setCamera(Minecraft game, float yaw) {
        game.player.setYRot(yaw);
        game.player.yRotO = yaw;
        game.player.setXRot(PITCH);
        game.player.xRotO = PITCH;
    }

    private void checkSemantics(Minecraft game, Window window, long now) throws IOException {
        if (now >= nextCheck) {
            System.out.println("HOSTPERF WAIT " + semanticStatus(game, now));
            nextCheck = now + 5 * SECOND;
        }
        if (!ready(game)) {
            stableSince = now;
            return;
        }
        if (!configured) configure(game, window);
        if (preparationFailure != null) throw new IllegalStateException("Fixture setup failed", preparationFailure);
        if (!prepared) return;
        setCamera(game, YAW);
        int loaded = game.level.getChunkSource().getLoadedChunksCount();
        long sections = SemanticsProbe.compiledSignature(game);
        boolean ready = loaded >= fullViewChunks && sections != 0 && game.levelRenderer.hasRenderedAllSections();
        if (!ready || loaded != warmChunks || sections != semanticSections) {
            warmChunks = loaded;
            semanticSections = sections;
            stableSince = now;
        }
        if (ready && !requestedSemanticRefresh && now - stableSince >= SECOND / 2) {
            if (semantics.beginResort(game)) {
                stableSince = now;
                return;
            }
            requestedSemanticRefresh = semantics.refreshVisibility(game);
            stableSince = now;
            return;
        }
        if (!semantics.armWhenReady(game, requestedSemanticRefresh && ready && now - stableSince >= WORLD_SETTLE)) return;
        if (HIDDEN) checkHiddenContext(window);
        stableSince = now;
        requestedSemanticRefresh = false;
        if (semantics.advance(game)) {
            done = true;
            System.out.println("HOSTPERF terrain reference excluded mobs=" + excludedMobs);
            Files.writeString(Path.of("semantics.ok"), "all four checkpoints passed\n");
            game.stop();
        } else if (semantics.switchingWorld()) {
            configured = prepared = false;
            warmChunks = -1;
        }
    }

    private String semanticStatus(Minecraft game, long now) {
        return semantics.progress(game) + " ready=" + ready(game) + " prepared=" + prepared
                + " chunks=" + warmChunks + "/" + fullViewChunks + " compiled=" + (semanticSections != 0)
                + " uploadsEmpty=" + (game.level != null && game.levelRenderer.hasRenderedAllSections())
                + " refreshed=" + requestedSemanticRefresh
                + " stableMs=" + (stableSince == 0 ? 0 : (now - stableSince) / 1_000_000);
    }

    private static int fullViewChunks() {
        int[] chunks = {0};
        ChunkTrackingView.of(new ChunkPos(0, 0), DISTANCE).forEach(pos -> chunks[0]++);
        return chunks[0];
    }

    private static boolean ready(Minecraft game) {
        return game.level != null && game.player != null && game.screen == null && game.getOverlay() == null && !game.isPaused();
    }

    private void configure(Minecraft game, Window window) {
        configured = true;
        if (semantics != null) {
            int flags = GL46C.glGetInteger(GL46C.GL_CONTEXT_FLAGS);
            require((flags & GL46C.GL_CONTEXT_FLAG_NO_ERROR_BIT) == 0,
                    "Correctness checks require GL error reporting");
            info.setProperty("gl.flags", Integer.toString(flags));
            info.setProperty("gl.no_error", "false");
        }
        if (Boolean.getBoolean("hostperf.syncDebug")) {
            org.lwjgl.opengl.GL43C.glEnable(org.lwjgl.opengl.GL43C.GL_DEBUG_OUTPUT_SYNCHRONOUS);
        }
        GLFW.glfwSetWindowTitle(window.getWindow(), "HaikalatHost performance - " + System.getProperty("hostperf.variant", "unknown"));
        if (HIDDEN) {
            checkHiddenContext(window);
            System.out.println("HOSTPERF hidden OpenGL context: " + GL11C.glGetString(GL11C.GL_VERSION));
        } else {
            GLFW.glfwFocusWindow(window.getWindow());
        }
        game.options.setCameraType(CameraType.FIRST_PERSON);
        game.mouseHandler.releaseMouse();
        game.player.setYRot(YAW);
        game.player.setXRot(PITCH);
        Vec3 savedPosition = game.player.position();
        station = traversal != null ? traversal.startAt(savedPosition) : mixed != null ? mixed.station(savedPosition)
                : dense != null ? dense.station(savedPosition) : savedPosition;
        var playerId = game.player.getUUID();
        var server = game.getSingleplayerServer();
        require(server != null && game.level.dimension() == net.minecraft.world.level.Level.OVERWORLD, "Expected a copied local Overworld");
        server.execute(() -> {
            try {
                var rules = server.getGameRules();
                rules.getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, server);
                rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, server);
                server.overworld().setDayTime(6000);
                server.overworld().setWeatherParameters(Integer.MAX_VALUE, 0, false, false);
                server.overworld().getEntitiesOfClass(Mob.class, AABB.ofSize(savedPosition, 128, 128, 128)).forEach(Mob::discard);
                if (traversal != null) traversal.prepare(server, playerId, station, YAW, PITCH);
                if (mixed != null) mixed.prepare(server, playerId, station, YAW, PITCH);
                if (dense != null) dense.prepare(server, playerId, station, YAW, PITCH);
                prepared = true;
            } catch (RuntimeException failure) {
                preparationFailure = failure;
            }
        });
        if (threads.isThreadCpuTimeSupported()) threads.setThreadCpuTimeEnabled(true);
        if (allocations != null && allocations.isThreadAllocatedMemorySupported()) allocations.setThreadAllocatedMemoryEnabled(true);
        if (semantics == null && Boolean.parseBoolean(System.getProperty("hostperf.gpuTiming", "true"))
                && GL.getCapabilities().OpenGL33) {
            timers = new Timers(gpu);
            if (terrain != null) terrain.enableGpu();
        }
        info.setProperty("gpu", GL11C.glGetString(GL11C.GL_RENDERER));
        info.setProperty("gl", GL11C.glGetString(GL11C.GL_VERSION));
        info.setProperty("java", System.getProperty("java.runtime.version"));
        info.setProperty("phases", String.join(",", PHASES));
        info.setProperty("render_thread_id", Long.toString(Thread.currentThread().threadId()));
        info.setProperty("mods", ModList.get().getMods().stream().map(m -> m.getModId() + "@" + m.getVersion()).sorted().toList().toString());
        require(ModList.get().isLoaded("haikalathost") == Boolean.getBoolean("hostperf.expectHost"), "Host presence did not match the run");
        require(ModList.get().isLoaded("sodium") == Boolean.getBoolean("hostperf.expectSodium"), "Sodium presence did not match the run");
        for (String id : System.getProperty("hostperf.expectAddons", "").split(",")) {
            if (!id.isEmpty()) require(ModList.get().isLoaded(id), "Missing benchmark add-on " + id);
        }
        require(game.getResourcePackRepository().getSelectedIds().contains("file/fixture.zip")
                == Boolean.getBoolean("hostperf.expectPack"), "Resource pack selection did not match the run");
        info.setProperty("camera", station + "; yaw=" + YAW + ", pitch=" + PITCH);
        info.setProperty("fixture", mixed != null ? "mixed" : dense != null ? "dense" : "world");
        if (dense != null) info.setProperty("dense.blocks", Integer.toString(DenseFixture.BLOCKS));
        info.setProperty("settings", WIDTH + "x" + HEIGHT + " " + GRAPHICS.name() + " render/sim " + DISTANCE + " vsync off cap off");
        info.setProperty("clouds", game.options.cloudStatus().get().name());
        info.setProperty("gpu_stride", timers == null ? "0" : Integer.toString(GPU_STRIDE));
    }

    private static void checkHiddenContext(Window window) {
        require(GLFW.glfwGetWindowAttrib(window.getWindow(), GLFW.GLFW_VISIBLE) == GLFW.GLFW_FALSE,
                "The semantic probe window is visible");
        require(GL.getCapabilities().OpenGL46, "The semantic probe requires OpenGL 4.6");
    }

    private void validate(Minecraft game, Window window) {
        require(window.getWidth() == WIDTH && window.getHeight() == HEIGHT
                && game.getMainRenderTarget().width == WIDTH && game.getMainRenderTarget().height == HEIGHT,
                "Wrong framebuffer: " + window.getWidth() + "x" + window.getHeight());
        require(!game.options.enableVsync().get() && window.getFramerateLimit() >= 260, "Vsync or frame limit was enabled");
        require(game.options.graphicsMode().get() == GRAPHICS && game.options.getEffectiveRenderDistance() == DISTANCE
                && game.options.simulationDistance().get() == DISTANCE, "Quality/distance changed");
        require(game.isWindowActive() || Boolean.getBoolean("hostperf.allowUnfocused"), "Game lost focus during sampling");
        if (traversal == null && game.player.position().distanceToSqr(station) >= 1.0) {
            throw new IllegalStateException("Player moved from the fixture camera position. Expected " + station
                    + ", got " + game.player.position());
        }
        if (mixed != null) mixed.verify(game, info);
    }

    private void startPhase() {
        int error = GL11C.glGetError();
        require(error == GL11C.GL_NO_ERROR, "GL error before sampling: 0x" + Integer.toHexString(error));
        System.out.println("HOSTPERF START " + PHASES[phase]);
        if (terrain != null && traversal != null) SectionTimings.start();
        threadStart = threads.getCurrentThreadCpuTime();
        allocatedStart = allocated();
        phaseStart = previousSwap = nextCheck = System.nanoTime();
        info.setProperty(PHASES[phase] + ".start_epoch_ms", Long.toString(System.currentTimeMillis()));
    }

    private long allocated() {
        return allocations == null || !allocations.isThreadAllocatedMemoryEnabled() ? -1 : allocations.getCurrentThreadAllocatedBytes();
    }

    private void stopPhase(long now) {
        String key = PHASES[phase];
        if (key.equals("motion")) {
            require(motionMin < -0.37 && motionMax > 0.37, "Camera did not complete the motion path");
            info.setProperty("motion.min_x_offset", Double.toString(motionMin));
            info.setProperty("motion.max_x_offset", Double.toString(motionMax));
        }
        long cpuEnd = threads.getCurrentThreadCpuTime(), allocatedEnd = allocated();
        info.setProperty(key + ".end_epoch_ms", Long.toString(System.currentTimeMillis()));
        if (terrain != null && traversal != null) SectionTimings.stop(info);
        info.setProperty(key + ".elapsed_ns", Long.toString(now - phaseStart));
        info.setProperty(key + ".thread_cpu_ns", Long.toString(threadStart < 0 ? -1 : cpuEnd - threadStart));
        info.setProperty(key + ".thread_allocated_bytes", Long.toString(allocatedStart < 0 ? -1 : allocatedEnd - allocatedStart));
        ends[phase++] = count;
        if (timers != null) timers.drain();
        if (terrain != null) terrain.drain();
        int error = GL11C.glGetError();
        require(error == GL11C.GL_NO_ERROR, "GL error after " + key + ": 0x" + Integer.toHexString(error));
    }

    private void finish(Minecraft game) throws IOException {
        if (timers != null) timers.close();
        for (FrameSeries series : new FrameSeries[] {intervals, renders, levels, gpu}) series.finish(count);
        try (var file = Files.newBufferedWriter(Path.of("frames.csv"))) {
            file.write("phase,frame,interval_ns,render_wall_ns,level_wall_ns,gpu_timestamp_ns,gpu_status\n");
            int segment = 0;
            for (int i = 0; i < count; i++) {
                if (i == ends[segment]) segment++;
                var status = gpu.statusAt(i);
                file.write(PHASES[segment] + "," + i + "," + intervals.nanosAt(i) + "," + renders.nanosAt(i)
                        + "," + levels.nanosAt(i) + "," + (status == FrameSeries.Status.AVAILABLE ? gpu.nanosAt(i) : "")
                        + "," + status + "\n");
            }
        }
        Files.writeString(Path.of("checks.csv"), checkpoints);
        Files.writeString(Path.of("warmup.csv"), warmupChecks);
        if (terrain != null) terrain.write();
        if (capture != null) capture.save(info);
        if (frusta != null) frusta.save(info);
        if (layers != null) layers.save(info);
        if (faces != null) faces.save(info);
        if (Boolean.getBoolean("hostperf.captureRanges")) RangeCapture.save(info);
        if (Boolean.getBoolean("hostperf.captureVisibility")) VisibilityCapture.save(info);
        if (traversal != null) {
            info.setProperty("upload_ready_at_end", Boolean.toString(game.levelRenderer.hasRenderedAllSections()));
        }
        if (!Boolean.getBoolean("hostperf.compact")) screenshot(game, "scene.png");
        try (var file = Files.newBufferedWriter(Path.of("result.properties.tmp"))) { info.store(file, "Accepted live client sampling"); }
        Files.move(Path.of("result.properties.tmp"), Path.of("result.properties"), StandardCopyOption.ATOMIC_MOVE);
        done = true;
        System.out.println("HOSTPERF PASS " + count + " frames");
        if (!KEEP_WINDOW) game.stop();
    }

    private static void screenshot(Minecraft game, String file) throws IOException {
        try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) { image.writeToFile(Path.of(file)); }
    }

    private static void require(boolean ok, String problem) { if (!ok) throw new IllegalStateException(problem); }

    private final class TerrainTimings {
        private static final String HEADER = "solid,cutout_mipped,cutout,translucent,tripwire";
        private final RenderType[] layers = {RenderType.solid(), RenderType.cutoutMipped(), RenderType.cutout(),
                RenderType.translucent(), RenderType.tripwire()};
        private final FrameSeries[] spans = new FrameSeries[layers.length + Preparation.values().length];
        private final FrameSeries[] gpuSpans = new FrameSeries[layers.length];
        private final Timers[] gpuTimers = new Timers[layers.length];
        private final long[] starts = new long[spans.length], elapsed = new long[spans.length];
        private final int[] depths = new int[spans.length];
        // An intercepted layer may return within one nanoTime tick. Its pending GPU
        // query still owns this frame, even when the confirmed CPU duration is zero.
        private final boolean[] observed = new boolean[spans.length];

        TerrainTimings() {
            for (int i = 0; i < spans.length; i++) spans[i] = new FrameSeries(SOURCE, 0, LIMIT);
        }

        void enableGpu() {
            for (int i = 0; i < gpuSpans.length; i++) {
                gpuSpans[i] = new FrameSeries(SOURCE, 0, LIMIT);
                gpuTimers[i] = new Timers(gpuSpans[i]);
            }
        }

        void drain() {
            for (Timers timer : gpuTimers) if (timer != null) timer.drain();
        }

        private int index(RenderType layer) {
            for (int i = 0; i < layers.length; i++) if (layers[i] == layer) return i;
            return -1;
        }

        void preparation(Preparation stage, boolean begin) {
            int i = layers.length + stage.ordinal();
            if (begin) {
                if (depths[i]++ == 0) starts[i] = System.nanoTime();
            } else if (--depths[i] == 0) {
                elapsed[i] += System.nanoTime() - starts[i];
                observed[i] = true;
            }
        }

        void start(RenderType layer) {
            int i = index(layer);
            if (i < 0 || depths[i]++ != 0) return;
            if (gpuTimers[i] != null && count % GPU_STRIDE == 0) {
                if (observed[i]) throw new IllegalStateException("Multiple independent layer spans in one sampled frame");
                if (!gpuTimers[i].begin(count)) gpuSpans[i].mark(SOURCE, count, FrameSeries.Status.SKIPPED);
            }
            starts[i] = System.nanoTime();
        }

        void end(RenderType layer) {
            int i = index(layer);
            if (i < 0 || --depths[i] != 0) return;
            elapsed[i] += System.nanoTime() - starts[i];
            observed[i] = true;
            if (gpuTimers[i] != null) gpuTimers[i].end();
        }

        void frame(int frame) {
            for (int i = 0; i < spans.length; i++) {
                if (depths[i] != 0) {
                    Object stage = i < layers.length ? layers[i] : Preparation.values()[i - layers.length];
                    throw new IllegalStateException("Unclosed terrain timing span " + stage + " depth=" + depths[i]);
                }
                if (observed[i]) spans[i].record(SOURCE, frame, elapsed[i]);
                else spans[i].mark(SOURCE, frame, FrameSeries.Status.NOT_REQUESTED);
                if (i < layers.length && gpuSpans[i] != null && (!observed[i] || frame % GPU_STRIDE != 0)) {
                    gpuSpans[i].mark(SOURCE, frame, FrameSeries.Status.NOT_REQUESTED);
                }
                elapsed[i] = 0;
                observed[i] = false;
            }
        }

        void write() throws IOException {
            for (var span : spans) span.finish(count);
            for (var timer : gpuTimers) if (timer != null) timer.close();
            for (var span : gpuSpans) if (span != null) span.finish(count);
            try (var file = Files.newBufferedWriter(Path.of("terrain-timing.csv"))) {
                file.write("phase,frame," + HEADER);
                for (Preparation stage : Preparation.values()) file.write("," + stage.name().toLowerCase(java.util.Locale.ROOT));
                if (gpuSpans[0] != null) {
                    for (String label : HEADER.split(",")) file.write("," + label + "_gpu_ns," + label + "_gpu_status");
                }
                file.newLine();
                int segment = 0;
                for (int frame = 0; frame < count; frame++) {
                    if (frame == ends[segment]) segment++;
                    file.write(PHASES[segment] + "," + frame);
                    for (var span : spans) {
                        file.write(',');
                        if (span.statusAt(frame) == FrameSeries.Status.AVAILABLE) file.write(Long.toString(span.nanosAt(frame)));
                    }
                    for (var span : gpuSpans) {
                        if (span == null) continue;
                        var status = span.statusAt(frame);
                        if (status == FrameSeries.Status.MISSING) throw new IllegalStateException("Missing GPU layer result");
                        file.write(',');
                        if (status == FrameSeries.Status.AVAILABLE) file.write(Long.toString(span.nanosAt(frame)));
                        file.write("," + status);
                    }
                    file.newLine();
                }
            }
        }
    }

    /** Timestamp pairs may nest and never claim another renderer's GL_TIME_ELAPSED target. */
    private static final class Timers implements AutoCloseable {
        private static final int SLOTS = 24;
        private final int[] queries = new int[2 * SLOTS], frames = new int[SLOTS];
        private final FrameSeries destination;
        private int cursor, started = -1;

        Timers(FrameSeries destination) {
            this.destination = destination;
            GL15C.glGenQueries(queries);
            Arrays.fill(frames, -1);
        }

        boolean begin(int frame) {
            if (frames[cursor] != -1) {
                if (GL15C.glGetQueryObjecti(queries[2 * cursor + 1], GL15C.GL_QUERY_RESULT_AVAILABLE) == 0) return false;
                read(cursor);
            }
            started = cursor;
            frames[cursor] = frame;
            GL33C.glQueryCounter(queries[2 * cursor], GL33C.GL_TIMESTAMP);
            cursor = (cursor + 1) % SLOTS;
            return true;
        }

        void end() {
            if (started < 0) return;
            GL33C.glQueryCounter(queries[2 * started + 1], GL33C.GL_TIMESTAMP);
            started = -1;
        }

        private void read(int slot) {
            long start = GL33C.glGetQueryObjectui64(queries[2 * slot], GL15C.GL_QUERY_RESULT);
            long end = GL33C.glGetQueryObjectui64(queries[2 * slot + 1], GL15C.GL_QUERY_RESULT);
            destination.record(SOURCE, frames[slot], end - start);
            frames[slot] = -1;
        }

        void drain() { for (int i = 0; i < SLOTS; i++) if (frames[i] != -1) read(i); }
        @Override public void close() { GL15C.glDeleteQueries(queries); }
    }
}
