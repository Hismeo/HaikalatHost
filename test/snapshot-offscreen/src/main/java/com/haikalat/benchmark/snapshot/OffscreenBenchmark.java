package com.haikalat.benchmark.snapshot;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Properties;
import java.util.concurrent.locks.LockSupport;

public final class OffscreenBenchmark {
    private static final Logger LOGGER = LoggerFactory.getLogger("Snapshot Off-screen Benchmark");
    private static final long FENCE_TIMEOUT_NS = 30_000_000_000L;
    private static final long QUERY_TIMEOUT_NS = 5_000_000_000L;

    private OffscreenBenchmark() {
    }

    public static void run() {
        RenderSystem.assertOnRenderThread();
        BenchmarkConfig config = BenchmarkConfig.read();
        GpuDevice device = RenderSystem.getDevice();
        DeviceInfo info = device.getDeviceInfo();
        String backend = info.backendName().toLowerCase(Locale.ROOT);
        String expectedBackend = System.getProperty("snapshotbench.backend", backend);
        if (!backend.equalsIgnoreCase(expectedBackend)) {
            throw new IllegalStateException("Requested " + expectedBackend + " but Minecraft started " + info.backendName());
        }
        if (!(info.timestampPeriod() > 0)) {
            throw new IllegalStateException("This backend did not report a GPU timestamp period");
        }
        Path folder = FabricLoader.getInstance().getGameDir().resolve("benchmark-results");
        LOGGER.info("Starting {} ({}, {}), {}x{}, {} sections, {} triangles per frame",
                info.backendName(), info.name(), info.driverInfo(), config.width(), config.height(),
                config.sections(), config.trianglesPerFrame());
        try (var terrain = new TerrainScene(device, config)) {
            Validation validation = validate(device, terrain, config);
            LOGGER.info("Validated {} pixels with matching color and depth coverage", validation.drawnPixels());
            Warmup warmup = warmUp(device, terrain, config);
            Files.createDirectories(folder);
            Files.deleteIfExists(folder.resolve("run.properties"));
            try (var samples = Files.newBufferedWriter(folder.resolve("frames.csv"));
                 var summary = Files.newBufferedWriter(folder.resolve("rounds.csv"))) {
                samples.write("backend,round,frame,cpu_submit_ns,gpu_ns\n");
                summary.write("backend,round,frames,submit_mean_ms,submit_p50_ms,submit_p95_ms,submit_p99_ms,"
                        + "gpu_mean_ms,gpu_p50_ms,gpu_p95_ms,gpu_p99_ms,completed_ms_per_frame\n");
                for (int round = 1; round <= config.rounds(); round++) {
                    measure(device, terrain, config, backend, round, samples, summary);
                }
            }
            writeMetadata(folder, info, config, validation, warmup);
        } catch (IOException error) {
            throw new IllegalStateException("Could not write benchmark results to " + folder, error);
        }
        LOGGER.info("Saved complete benchmark to {}", folder);
    }

    private static Warmup warmUp(GpuDevice device, TerrainScene scene, BenchmarkConfig config) {
        long start = System.nanoTime();
        long minDuration = config.warmupMs() * 1_000_000L;
        int frames = 0;
        do {
            for (int frame = 1; frame <= config.batch(); frame++) {
                CommandEncoder encoder = device.createCommandEncoder();
                scene.draw(encoder);
                if (frame == config.batch()) {
                    submitAndWait(encoder);
                } else {
                    encoder.submit();
                }
            }
            frames += config.batch();
        } while (frames < config.warmup() || System.nanoTime() - start < minDuration);
        long durationMs = (System.nanoTime() - start) / 1_000_000L;
        LOGGER.info("Warmed up {} frames over {} ms", frames, durationMs);
        return new Warmup(frames, durationMs);
    }

    private static void measure(GpuDevice device, TerrainScene scene, BenchmarkConfig config, String backend,
                                int round, BufferedWriter samples, BufferedWriter summary) throws IOException {
        int frames = config.frames();
        long[] cpu = new long[frames];
        double[] gpu = new double[frames];
        long completed = 0;
        try (GpuQueryPool queries = device.createTimestampQueryPool(frames * 2)) {
            for (int first = 0; first < frames; first += config.batch()) {
                int last = Math.min(first + config.batch(), frames) - 1;
                long batchStart = System.nanoTime();
                for (int frame = first; frame <= last; frame++) {
                    long start = System.nanoTime();
                    CommandEncoder encoder = device.createCommandEncoder();
                    encoder.writeTimestamp(queries, frame * 2);
                    scene.draw(encoder);
                    encoder.writeTimestamp(queries, frame * 2 + 1);
                    // The Vulkan fence captures the current submission number before submit() advances it.
                    try (GpuFence fence = frame == last ? encoder.createFence() : null) {
                        encoder.submit();
                        cpu[frame] = System.nanoTime() - start;
                        if (fence != null) {
                            await(fence);
                        }
                    }
                }
                completed += System.nanoTime() - batchStart;
            }
            int queryReadSize = config.batch() * 2;
            for (int first = 0; first < frames * 2; first += queryReadSize) {
                OptionalLong[] values = awaitTimestamps(queries, first, Math.min(queryReadSize, frames * 2 - first));
                for (int i = 0; i < values.length; i += 2) {
                    long start = values[i].orElseThrow(() -> new IllegalStateException("GPU start timestamp unavailable"));
                    long end = values[i + 1].orElseThrow(() -> new IllegalStateException("GPU end timestamp unavailable"));
                    if (end <= start) {
                        throw new IllegalStateException("Non-positive GPU timestamp interval");
                    }
                    gpu[(first + i) / 2] = (end - start) * (double) device.getDeviceInfo().timestampPeriod();
                }
            }
        }
        for (int frame = 0; frame < frames; frame++) {
            samples.write(String.format(Locale.ROOT, "%s,%d,%d,%d,%.3f%n", backend, round, frame + 1, cpu[frame], gpu[frame]));
        }
        double[] cpuMs = Arrays.stream(cpu).mapToDouble(nanos -> nanos / 1e6).toArray();
        double[] gpuMs = Arrays.stream(gpu).map(nanos -> nanos / 1e6).toArray();
        double completedMs = completed / (1e6 * frames);
        summary.write(String.format(Locale.ROOT, "%s,%d,%d,%s,%s,%.6f%n", backend, round, frames,
                statistics(cpuMs), statistics(gpuMs), completedMs));
        LOGGER.info("Round {}/{}: submit {} ms, GPU {} ms, completed {} ms per frame", round, config.rounds(),
                String.format(Locale.ROOT, "%.3f", mean(cpuMs)), String.format(Locale.ROOT, "%.3f", mean(gpuMs)),
                String.format(Locale.ROOT, "%.3f", completedMs));
    }

    private static OptionalLong[] awaitTimestamps(GpuQueryPool queries, int first, int length) {
        long deadline = System.nanoTime() + QUERY_TIMEOUT_NS;
        while (true) {
            OptionalLong[] values = queries.getValues(first, length);
            if (Arrays.stream(values).allMatch(OptionalLong::isPresent)) {
                return values;
            }
            // A completed render fence does not guarantee immediate CPU visibility of GL query results.
            if (System.nanoTime() >= deadline) {
                throw new IllegalStateException("Timed out waiting for GPU timestamps starting at query " + first);
            }
            LockSupport.parkNanos(100_000);
        }
    }

    private static String statistics(double[] samples) {
        Arrays.sort(samples);
        return String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f", mean(samples), percentile(samples, 0.50),
                percentile(samples, 0.95), percentile(samples, 0.99));
    }

    private static double mean(double[] values) {
        return Arrays.stream(values).average().orElseThrow();
    }

    private static double percentile(double[] sorted, double percentile) {
        double index = (sorted.length - 1) * percentile;
        int lower = (int) index;
        int upper = Math.min(lower + 1, sorted.length - 1);
        return sorted[lower] + (sorted[upper] - sorted[lower]) * (index - lower);
    }

    private static Validation validate(GpuDevice device, TerrainScene scene, BenchmarkConfig config) {
        int bytes = config.width() * config.height() * Integer.BYTES;
        int usage = GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST;
        try (GpuBuffer colorBuffer = device.createBuffer(() -> "Benchmark RGBA verification", usage, bytes);
             GpuBuffer depthBuffer = device.createBuffer(() -> "Benchmark depth verification", usage, bytes)) {
            CommandEncoder encoder = device.createCommandEncoder();
            scene.draw(encoder);
            encoder.copyTextureToBuffer(scene.color(), colorBuffer, 0, 0);
            encoder.copyTextureToBuffer(scene.depth(), depthBuffer, 0, 0);
            submitAndWait(encoder);
            try (var colorMap = colorBuffer.map(true, false); var depthMap = depthBuffer.map(true, false)) {
                ByteBuffer color = colorMap.data();
                ByteBuffer depth = depthMap.data().order(ByteOrder.nativeOrder());
                int drawnPixels = 0;
                for (int p = 0; p < bytes; p += Integer.BYTES) {
                    boolean colored = (color.get(p) & 0xff) != 4 || (color.get(p + 1) & 0xff) != 8
                            || (color.get(p + 2) & 0xff) != 16;
                    float z = depth.getFloat(p);
                    if (colored != (z != 0.0f) || (colored && Math.abs(z - 0.5f) > 1e-6f)
                            || !Float.isFinite(z) || (color.get(p + 3) & 0xff) != 255) {
                        throw new IllegalStateException("Off-screen color/depth validation failed at pixel " + (p / 4)
                                + " with depth " + z);
                    }
                    if (colored) {
                        drawnPixels++;
                    }
                }
                if (drawnPixels == 0 || drawnPixels == config.width() * config.height()) {
                    throw new IllegalStateException("Unexpected coverage in the off-screen terrain fixture: " + drawnPixels);
                }
                return new Validation(drawnPixels, hash(color, config), hash(depth, config));
            }
        }
    }

    private static String hash(ByteBuffer pixels, BenchmarkConfig config) {
        try {
            var forward = MessageDigest.getInstance("SHA-256");
            var reversed = MessageDigest.getInstance("SHA-256");
            int rowSize = config.width() * Integer.BYTES;
            for (int row = 0; row < config.height(); row++) {
                forward.update(pixels.slice(row * rowSize, rowSize));
                reversed.update(pixels.slice((config.height() - row - 1) * rowSize, rowSize));
            }
            String first = HexFormat.of().formatHex(forward.digest());
            String second = HexFormat.of().formatHex(reversed.digest());
            return first.compareTo(second) <= 0 ? first : second;
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private static void submitAndWait(CommandEncoder encoder) {
        try (GpuFence fence = encoder.createFence()) {
            encoder.submit();
            await(fence);
        }
    }

    private static void await(GpuFence fence) {
        if (!fence.awaitCompletion(FENCE_TIMEOUT_NS)) {
            throw new IllegalStateException("Timed out waiting for the off-screen GPU commands");
        }
    }

    private static void writeMetadata(Path folder, DeviceInfo device, BenchmarkConfig config, Validation validation, Warmup warmup) throws IOException {
        Properties metadata = new Properties();
        metadata.setProperty("minecraft", "26.4-snapshot-10");
        metadata.setProperty("java", System.getProperty("java.version"));
        metadata.setProperty("backend", device.backendName());
        metadata.setProperty("device", device.name());
        metadata.setProperty("driver", device.driverInfo());
        metadata.setProperty("gpu_timestamp_period_ns", Float.toString(device.timestampPeriod()));
        metadata.setProperty("path", "vanilla-solid-draw-separate");
        metadata.setProperty("width", Integer.toString(config.width()));
        metadata.setProperty("height", Integer.toString(config.height()));
        metadata.setProperty("sections", Integer.toString(config.sections()));
        metadata.setProperty("quads_per_section", Integer.toString(config.quadsPerSection()));
        metadata.setProperty("triangles_per_frame", Integer.toString(config.trianglesPerFrame()));
        metadata.setProperty("warmup_frames", Integer.toString(warmup.frames()));
        metadata.setProperty("warmup_ms", Long.toString(warmup.durationMs()));
        metadata.setProperty("frames_per_round", Integer.toString(config.frames()));
        metadata.setProperty("rounds", Integer.toString(config.rounds()));
        metadata.setProperty("frames_per_batch", Integer.toString(config.batch()));
        metadata.setProperty("drawn_pixels", Integer.toString(validation.drawnPixels()));
        metadata.setProperty("rgba_sha256", validation.colorHash());
        metadata.setProperty("depth_sha256", validation.depthHash());
        try (var output = Files.newBufferedWriter(folder.resolve("run.properties"))) {
            metadata.store(output, "Minecraft snapshot off-screen benchmark");
        }
    }

    private record Warmup(int frames, long durationMs) {
    }

    private record Validation(int drawnPixels, String colorHash, String depthHash) {
    }
}
