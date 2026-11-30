package com.haikalat.check.performance;

import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.CameraType;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL33C;

import java.io.IOException;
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
    private static final long WARMUP = Long.getLong("hostperf.warmup", 15L) * SECOND;
    private static final long DEADLINE = Long.getLong("hostperf.deadline", 300L) * SECOND;
    private static final long DURATION = Long.getLong("hostperf.duration", 15L) * SECOND;
    private static final int DISTANCE = Integer.getInteger("hostperf.distance", 16);
    private static final int WIDTH = Integer.getInteger("hostperf.width", 1280);
    private static final int HEIGHT = Integer.getInteger("hostperf.height", 720);
    private static final GraphicsStatus GRAPHICS = GraphicsStatus.valueOf(System.getProperty("hostperf.graphics", "FANCY"));
    private static final float YAW = Float.parseFloat(System.getProperty("hostperf.yaw", "80.85"));
    private static final float PITCH = Float.parseFloat(System.getProperty("hostperf.pitch", "38.25"));
    private static final boolean KEEP_WINDOW = Boolean.getBoolean("hostperf.keepWindow");
    private static final boolean TRAVERSE = Boolean.getBoolean("hostperf.traverse");
    private static final int LIMIT = 1 << (TRAVERSE && Integer.getInteger("hostperf.travelLegs", 1) > 1 ? 20 : 18);
    private static final String[] PHASES = TRAVERSE ? new String[]{"traverse"} : new String[]{"fixed", "turn"};
    private static LiveProbe instance;

    private final long[] intervals = new long[LIMIT], renders = new long[LIMIT], gpu = new long[LIMIT];
    private final int[] ends = new int[PHASES.length];
    private final Properties info = new Properties();
    private final TraversalFixture traversal = TRAVERSE ? new TraversalFixture() : null;
    private final StringBuilder checkpoints = new StringBuilder(
            "phase,elapsed_ns,focused,loaded_chunks,rendered_sections,upload_queue_empty,route_step,client_chunk_loads,client_chunk_unloads\n");
    private final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final com.sun.management.ThreadMXBean allocations = threads instanceof com.sun.management.ThreadMXBean bean ? bean : null;
    private final long startup = System.nanoTime();
    private long stableSince, phaseStart, previousSwap, nextCheck, threadStart, allocatedStart, renderStart, renderNs;
    private int phase, count, warmChunks = -1;
    private volatile boolean prepared;
    private volatile RuntimeException preparationFailure;
    private boolean configured, done;
    private Vec3 station;
    private Timers timers;

    public LiveProbe() {
        instance = this;
        NeoForge.EVENT_BUS.addListener(this::beginRender);
        NeoForge.EVENT_BUS.addListener(this::endRender);
    }

    public static void swapped(Window window) {
        if (instance != null && !instance.done) instance.onSwap(window);
    }

    private void beginRender(RenderFrameEvent.Pre event) {
        if (phaseStart == 0 || done) return;
        renderStart = System.nanoTime();
        if (timers != null && (count & 7) == 0) timers.begin(count);
    }

    private void endRender(RenderFrameEvent.Post event) {
        if (phaseStart == 0 || done) return;
        renderNs = System.nanoTime() - renderStart;
        if (timers != null) timers.end();
    }

    private void onSwap(Window window) {
        long now = System.nanoTime();
        Minecraft game = Minecraft.getInstance();
        if (game == null || !game.isRunning()) return;
        try {
            if (now - startup >= DEADLINE) throw new IllegalStateException("No complete benchmark within " + DEADLINE / SECOND + " seconds");
            if (!ready(game)) {
                require(phaseStart == 0, "World or screen changed during sampling");
                return;
            }
            if (!configured) configure(game, window);
            if (preparationFailure != null) throw new IllegalStateException("Fixture setup failed", preparationFailure);
            if (!prepared) return;
            if (phaseStart == 0) {
                if (traversal != null && !traversal.atOrigin(game)) return;
                int loaded = game.level.getChunkSource().getLoadedChunksCount();
                if (loaded != warmChunks) { warmChunks = loaded; stableSince = now; }
                int minChunks = (2 * DISTANCE + 1) * (2 * DISTANCE + 1) * 2 / 3;
                if (loaded < minChunks || now - stableSince < WARMUP || !game.levelRenderer.hasRenderedAllSections()) return;
                validate(game, window);
                startPhase(now);
                if (traversal != null) traversal.start();
                return;
            }
            require(count < LIMIT, "Frame buffer exhausted");
            require(renderNs > 0, "Missing game render span");
            intervals[count] = now - previousSwap;
            renders[count] = renderNs;
            count++;
            previousSwap = now;
            renderNs = 0;
            if (traversal != null) traversal.recordRenderedStep(game, now, phaseStart);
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
                stableSince = System.nanoTime() - Math.max(0, WARMUP - 2 * SECOND);
            }
            float yaw = phase == 0 || phaseStart == 0 ? YAW : YAW + 360.0f * (now - phaseStart) / DURATION;
            game.player.setYRot(yaw);
            game.player.yRotO = yaw;
            game.player.setXRot(PITCH);
            game.player.xRotO = PITCH;
        } catch (Exception | AssertionError failure) {
            done = true;
            failure.printStackTrace();
            try { Files.writeString(Path.of("failure.txt"), failure.toString()); }
            catch (IOException io) { failure.addSuppressed(io); }
            finally { if (!KEEP_WINDOW) game.stop(); }
        }
    }

    private static boolean ready(Minecraft game) {
        return game.level != null && game.player != null && game.screen == null && game.getOverlay() == null && !game.isPaused();
    }

    private void configure(Minecraft game, Window window) {
        configured = true;
        GLFW.glfwSetWindowTitle(window.getWindow(), "HaikalatHost performance - " + System.getProperty("hostperf.variant", "unknown"));
        GLFW.glfwFocusWindow(window.getWindow());
        game.options.setCameraType(CameraType.FIRST_PERSON);
        game.mouseHandler.releaseMouse();
        game.player.setYRot(YAW);
        game.player.setXRot(PITCH);
        Vec3 savedPosition = game.player.position();
        station = traversal == null ? savedPosition : traversal.startAt(savedPosition);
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
                prepared = true;
            } catch (RuntimeException failure) {
                preparationFailure = failure;
            }
        });
        if (threads.isThreadCpuTimeSupported()) threads.setThreadCpuTimeEnabled(true);
        if (allocations != null && allocations.isThreadAllocatedMemorySupported()) allocations.setThreadAllocatedMemoryEnabled(true);
        if (Boolean.parseBoolean(System.getProperty("hostperf.gpuTiming", "true")) && GL.getCapabilities().OpenGL33) timers = new Timers();
        info.setProperty("gpu", GL11C.glGetString(GL11C.GL_RENDERER));
        info.setProperty("gl", GL11C.glGetString(GL11C.GL_VERSION));
        info.setProperty("java", System.getProperty("java.runtime.version"));
        info.setProperty("phases", String.join(",", PHASES));
        info.setProperty("render_thread_id", Long.toString(Thread.currentThread().threadId()));
        info.setProperty("mods", ModList.get().getMods().stream().map(m -> m.getModId() + "@" + m.getVersion()).sorted().toList().toString());
        require(ModList.get().isLoaded("haikalathost") == Boolean.getBoolean("hostperf.expectHost"), "Host presence did not match the run");
        require(ModList.get().isLoaded("sodium") == Boolean.getBoolean("hostperf.expectSodium"), "Sodium presence did not match the run");
        info.setProperty("camera", station + "; yaw=" + YAW + ", pitch=" + PITCH);
        info.setProperty("settings", WIDTH + "x" + HEIGHT + " " + GRAPHICS.name() + " render/sim " + DISTANCE + " vsync off cap off");
        info.setProperty("clouds", game.options.cloudStatus().get().name());
        info.setProperty("gpu_stride", timers == null ? "0" : "8");
    }

    private void validate(Minecraft game, Window window) {
        require(window.getWidth() == WIDTH && window.getHeight() == HEIGHT
                && game.getMainRenderTarget().width == WIDTH && game.getMainRenderTarget().height == HEIGHT,
                "Wrong framebuffer: " + window.getWidth() + "x" + window.getHeight());
        require(!game.options.enableVsync().get() && window.getFramerateLimit() >= 260, "Vsync or frame limit was enabled");
        require(game.options.graphicsMode().get() == GRAPHICS && game.options.getEffectiveRenderDistance() == DISTANCE
                && game.options.simulationDistance().get() == DISTANCE, "Quality/distance changed");
        require(game.isWindowActive() || Boolean.getBoolean("hostperf.allowUnfocused"), "Game lost focus during sampling");
        if (traversal == null) require(game.player.position().distanceToSqr(station) < 1.0, "Player moved from the fixture camera position");
    }

    private void startPhase(long now) {
        int error = GL11C.glGetError();
        require(error == GL11C.GL_NO_ERROR, "GL error before sampling: 0x" + Integer.toHexString(error));
        System.out.println("HOSTPERF START " + PHASES[phase]);
        phaseStart = previousSwap = nextCheck = now;
        threadStart = threads.getCurrentThreadCpuTime();
        allocatedStart = allocated();
        info.setProperty(PHASES[phase] + ".start_epoch_ms", Long.toString(System.currentTimeMillis()));
    }

    private long allocated() {
        return allocations == null || !allocations.isThreadAllocatedMemoryEnabled() ? -1 : allocations.getCurrentThreadAllocatedBytes();
    }

    private void stopPhase(long now) {
        String key = PHASES[phase];
        long cpuEnd = threads.getCurrentThreadCpuTime(), allocatedEnd = allocated();
        info.setProperty(key + ".end_epoch_ms", Long.toString(System.currentTimeMillis()));
        info.setProperty(key + ".elapsed_ns", Long.toString(now - phaseStart));
        info.setProperty(key + ".thread_cpu_ns", Long.toString(threadStart < 0 ? -1 : cpuEnd - threadStart));
        info.setProperty(key + ".thread_allocated_bytes", Long.toString(allocatedStart < 0 ? -1 : allocatedEnd - allocatedStart));
        ends[phase++] = count;
        if (timers != null) timers.drain();
        int error = GL11C.glGetError();
        require(error == GL11C.GL_NO_ERROR, "GL error after " + key + ": 0x" + Integer.toHexString(error));
    }

    private void finish(Minecraft game) throws IOException {
        if (timers != null) timers.close();
        try (var file = Files.newBufferedWriter(Path.of("frames.csv"))) {
            file.write("phase,frame,interval_ns,render_wall_ns,gpu_timestamp_ns\n");
            int segment = 0;
            for (int i = 0; i < count; i++) {
                if (i == ends[segment]) segment++;
                file.write(PHASES[segment] + "," + i + "," + intervals[i] + "," + renders[i] + "," + (gpu[i] > 0 ? gpu[i] : "") + "\n");
            }
        }
        Files.writeString(Path.of("checks.csv"), checkpoints);
        if (traversal != null) {
            info.setProperty("upload_ready_at_end", Boolean.toString(game.levelRenderer.hasRenderedAllSections()));
        }
        screenshot(game, "scene.png");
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

    private final class Timers implements AutoCloseable {
        private static final int SLOTS = 24;
        private final int[] queries = new int[2 * SLOTS], frames = new int[SLOTS];
        private int cursor, started = -1;

        Timers() { GL15C.glGenQueries(queries); Arrays.fill(frames, -1); }

        void begin(int frame) {
            if (frames[cursor] != -1) {
                if (GL15C.glGetQueryObjecti(queries[2 * cursor + 1], GL15C.GL_QUERY_RESULT_AVAILABLE) == 0) return;
                read(cursor);
            }
            started = cursor;
            frames[cursor] = frame;
            GL33C.glQueryCounter(queries[2 * cursor], GL33C.GL_TIMESTAMP);
            cursor = (cursor + 1) % SLOTS;
        }

        void end() {
            if (started < 0) return;
            GL33C.glQueryCounter(queries[2 * started + 1], GL33C.GL_TIMESTAMP);
            started = -1;
        }

        private void read(int slot) {
            long start = GL33C.glGetQueryObjectui64(queries[2 * slot], GL15C.GL_QUERY_RESULT);
            long end = GL33C.glGetQueryObjectui64(queries[2 * slot + 1], GL15C.GL_QUERY_RESULT);
            gpu[frames[slot]] = Math.max(0, end - start);
            frames[slot] = -1;
        }

        void drain() { for (int i = 0; i < SLOTS; i++) if (frames[i] != -1) read(i); }
        @Override public void close() { GL15C.glDeleteQueries(queries); }
    }
}
