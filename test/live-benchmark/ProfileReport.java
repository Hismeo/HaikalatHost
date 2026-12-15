import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/** Read JFR stacks within HKLBenchmark Measurement events or scored live FrameSeries windows. */
public class ProfileReport {
    private static final String HOST = "com.haikalat.host.";
    private static final String CORE = "com.kaleblangley.haikalat.";
    private static final String LEVEL = "net.minecraft.client.renderer.LevelRenderer";

    public static void main(String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Pass live case directories or JMH profile.jfr files");
        boolean segments = args[0].equals("--segments");
        for (int i = segments ? 1 : 0; i < args.length; i++) {
            Path path = Path.of(args[i]);
            if (Files.isRegularFile(path)) jmh(path);
            else report(path, segments);
        }
    }

    private record Measurement(String preset, String variant, int iteration, Instant start, Instant end) {
        boolean contains(Instant time) { return !time.isBefore(start) && time.isBefore(end); }
    }

    private static void jmh(Path path) throws Exception {
        List<Measurement> measurements = new ArrayList<>();
        try (var recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                if (event.getEventType().getName().equals("benchmark.Measurement")) {
                    measurements.add(new Measurement(event.getString("preset"), event.getString("variant"),
                            event.getInt("iteration"), event.getStartTime(), event.getEndTime()));
                }
            }
        }
        if (measurements.isEmpty()) throw new IllegalArgumentException("No HKLBenchmark Measurement events in " + path);
        measurements.sort(Comparator.comparing(Measurement::start));
        Map<String, Long> samples = new HashMap<>(), owned = new HashMap<>(), allocations = new HashMap<>();
        int measured = 0, workload = 0, allocated = 0;
        try (var recording = new RecordingFile(path)) {
            while (recording.hasMoreEvents()) {
                var event = recording.readEvent();
                String name = event.getEventType().getName();
                boolean sample = name.equals("jdk.ExecutionSample") || name.equals("jdk.NativeMethodSample");
                if (!sample && !name.equals("jdk.ObjectAllocationSample")) continue;
                if (event.getStackTrace() == null || measurements.stream().noneMatch(m -> m.contains(event.getStartTime()))) continue;
                var stack = event.getStackTrace().getFrames();
                if (stack.isEmpty()) continue;
                if (sample) measured++;
                boolean inWorkload = false;
                var owners = new HashSet<String>();
                for (RecordedFrame frame : stack) {
                    String current = method(frame.getMethod());
                    if (current.equals("com.haikalat.benchmark.PresetBenchmark.execute")) inWorkload = true;
                    if (owned(current)) owners.add(current);
                }
                if (!inWorkload) continue;
                String top = method(stack.getFirst().getMethod());
                if (sample) {
                    workload++;
                    add(samples, top, 1);
                    for (String owner : owners) add(owned, owner, 1);
                } else {
                    allocated++;
                    add(allocations, event.getClass("objectClass").getName() + " via " + top, event.getLong("weight"));
                }
            }
        }
        System.out.println(path);
        for (var m : measurements) {
            System.out.printf(Locale.ROOT, "%s %s iteration %d: %.3fs%n", m.preset, m.variant, m.iteration,
                    Duration.between(m.start, m.end).toNanos() / 1e9);
        }
        System.out.printf(Locale.ROOT, "JMH workload samples %d/%d, workload allocation samples %d%n", workload, measured, allocated);
        print("Workload top frames (samples)", samples, 12);
        print("Host/Core stack frames (inclusive samples)", owned, 16);
        print("Workload allocations (sample weight in bytes)", allocations, 12);
    }

    private static void report(Path folder, boolean segments) throws Exception {
        Properties result = new Properties();
        try (var input = Files.newInputStream(folder.resolve("result.properties"))) {
            result.load(input);
        }
        long renderThread = Long.parseLong(result.getProperty("render_thread_id"));
        List<Phase> phases = new ArrayList<>();
        Map<String, Phase> scored = new HashMap<>();
        for (String name : result.getProperty("phases").split(",")) {
            String startKey = name + ".warmup_start_epoch_ms";
            if (result.containsKey(startKey)) {
                Instant start = instant(result, startKey);
                Instant end = instant(result, name + ".warmup_end_epoch_ms");
                int part = 1;
                while (start.isBefore(end)) {
                    Instant next = start.plusSeconds(10);
                    // The gate is checked at swap. Fold the last fractional second into the final checkpoint.
                    if (next.plusSeconds(1).isAfter(end)) next = end;
                    phases.add(new Phase(name + "/warmup-" + part++, start, next, false));
                    start = next;
                }
            }
            var phase = new Phase(name, instant(result, name + ".start_epoch_ms"),
                    instant(result, name + ".end_epoch_ms"), true);
            scored.put(name, phase);
            phases.add(phase);
        }
        try (var lines = Files.lines(folder.resolve("frames.csv"))) {
            lines.skip(1).forEach(line -> {
                String[] columns = line.split(",", -1);
                scored.get(columns[0]).frame(Integer.parseInt(columns[1]), Long.parseLong(columns[2]));
            });
        }
        if (segments) splitTraversal(folder, phases, scored.get("traverse"));
        for (Phase phase : phases) if (phase.scored) phase.selectTail();
        try (var recording = new RecordingFile(folder.resolve("profile.jfr"))) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String type = event.getEventType().getName();
                switch (type) {
                    case "jdk.GCPhasePause", "jdk.Compilation" -> {
                        for (Phase phase : phases) phase.interval(type, event);
                    }
                    case "jdk.Deoptimization" -> {
                        if (isRenderThread(event.getThread(), renderThread)) {
                            for (Phase phase : phases) if (phase.contains(event)) phase.deoptimize(event);
                        }
                    }
                    case "jdk.ExecutionSample", "jdk.NativeMethodSample", "jdk.ObjectAllocationSample" -> {
                        boolean sampled = !type.equals("jdk.ObjectAllocationSample");
                        RecordedThread thread = sampled ? event.getThread("sampledThread") : event.getThread();
                        boolean render = isRenderThread(thread, renderThread);
                        if ((!sampled && !render) || event.getStackTrace() == null) continue;
                        var stack = event.getStackTrace().getFrames();
                        if (stack.isEmpty()) continue;
                        for (Phase phase : phases) {
                            if (!phase.scored || !phase.contains(event)) continue;
                            long offset = Duration.between(phase.start, event.getStartTime()).toNanos();
                            if (sampled) phase.hitchSample(offset, render, thread, stack);
                            if (render) {
                                boolean slow = phase.inTail(offset);
                                if (sampled) phase.execution(type, stack, slow);
                                else phase.allocation(event.getClass("objectClass").getName(), event.getLong("weight"), stack, slow);
                            }
                            break;
                        }
                    }
                    default -> { }
                }
            }
        }
        System.out.println(folder);
        for (Phase phase : phases) phase.print();
    }

    /** Use each segment's own tail threshold. Keep original frame IDs for joining with terrain-timing.csv. */
    private static void splitTraversal(Path folder, List<Phase> phases, Phase route) throws Exception {
        if (route == null || !phases.remove(route)) throw new IllegalArgumentException("Missing traverse phase");
        int cursor = 0;
        var lines = Files.readAllLines(folder.resolve("route-segments.csv"));
        for (String line : lines.subList(1, lines.size())) {
            String[] values = line.split(",", -1);
            int last = cursor + Integer.parseInt(values[3]);
            if (last <= cursor || last > route.frames.size()) throw new IllegalArgumentException("Bad route segment " + line);
            long begin = route.frames.get(cursor).begin;
            long end = route.frames.get(last - 1).end;
            if (Math.round(Double.parseDouble(values[4]) * 1e9) != end - begin) {
                throw new IllegalArgumentException("Route segment does not match frame intervals: " + line);
            }
            Phase segment = new Phase("leg-" + values[0] + "/" + values[1] + "/" + values[2],
                    route.start.plusNanos(begin), route.start.plusNanos(end), true);
            for (; cursor < last; cursor++) segment.frame(cursor, route.frames.get(cursor).duration());
            phases.add(segment);
        }
        if (cursor != route.frames.size()) throw new IllegalArgumentException("Incomplete route segments");
    }

    private static boolean isRenderThread(RecordedThread thread, long renderThread) {
        return thread != null && thread.getJavaThreadId() == renderThread;
    }

    private static Instant instant(Properties result, String key) {
        return Instant.ofEpochMilli(Long.parseLong(result.getProperty(key)));
    }

    private static String method(RecordedMethod method) {
        return method == null ? "<unknown>" : method.getType().getName() + "." + method.getName();
    }

    private static boolean owned(String name) {
        return name.startsWith(HOST) || name.startsWith(CORE) || name.contains("$haikalathost$haikalatHost$");
    }

    private static String allocationOrigin(List<RecordedFrame> stack) {
        for (RecordedFrame frame : stack) {
            String name = method(frame.getMethod());
            if (owned(name)) return name;
            // Game/mod frames own their allocations even when the Host wraps the enclosing render call.
            if (!(name.startsWith("java.") || name.startsWith("jdk.") || name.startsWith("sun.")
                    || name.startsWith("org.joml.") || name.startsWith("org.lwjgl.")
                    || name.startsWith("it.unimi.dsi.fastutil."))) return null;
        }
        return null;
    }

    private static String stage(String name) {
        return switch (name) {
            case LEVEL + ".renderSectionLayer" -> "terrain";
            case LEVEL + ".compileSections" -> "section compile/upload";
            case LEVEL + ".setupRender" -> "visibility";
            case LEVEL + ".renderSky" -> "sky";
            case LEVEL + ".renderClouds" -> "clouds";
            case LEVEL + ".renderSnowAndRain" -> "weather";
            case LEVEL + ".renderEntity",
                    "net.minecraft.client.renderer.entity.EntityRenderDispatcher.render",
                    "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher.render" -> "entities";
            case "net.minecraft.client.particle.ParticleEngine.render" -> "particle rendering";
            case "net.minecraft.client.particle.ParticleEngine.tick" -> "particle tick";
            case "net.minecraft.client.renderer.PostPass.process",
                    "net.minecraft.client.renderer.PostChain.process" -> "post-processing";
            case "net.minecraft.client.gui.Gui.render", "net.minecraft.client.gui.GuiGraphics.drawString",
                    "net.neoforged.neoforge.client.gui.GuiLayerManager.render" -> "GUI";
            default -> null;
        };
    }

    private static void add(Map<String, Long> counts, String key, long weight) {
        counts.merge(key, weight, Long::sum);
    }

    private static void print(String title, Map<String, Long> counts, int limit) {
        if (counts.isEmpty()) return;
        System.out.println("  " + title);
        counts.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey())).limit(limit)
                .forEach(entry -> System.out.printf(Locale.ROOT, "    %12d  %s%n", entry.getValue(), entry.getKey()));
    }

    private record Interval(long begin, long end) {
        boolean overlaps(Interval other) { return begin < other.end && other.begin < end; }
        long duration() { return end - begin; }
        long overlapNs(List<Interval> events) {
            return events.stream().filter(this::overlaps)
                    .mapToLong(event -> Math.min(end, event.end) - Math.max(begin, event.begin)).sum();
        }
    }

    /** JFR samples and concurrent compiler events are context, not per-thread CPU utilization. */
    private static final class Hitch {
        final int frame;
        final Interval span;
        int render, workers, other;
        final Map<String, Long> work = new HashMap<>();

        Hitch(int frame, Interval span) {
            this.frame = frame;
            this.span = span;
        }

        void observe(boolean onRender, RecordedThread thread, List<RecordedFrame> stack) {
            if (onRender) {
                render++;
            } else if (thread != null && thread.getJavaName() != null && thread.getJavaName().startsWith("Worker-Main-")) {
                workers++;
                for (RecordedFrame frame : stack) {
                    String name = method(frame.getMethod());
                    if (name.startsWith("net.minecraft.world.level.levelgen.")) {
                        add(work, "world generation", 1);
                        return;
                    }
                    if (name.startsWith("net.minecraft.client.renderer.chunk.")) {
                        add(work, "render sections", 1);
                        return;
                    }
                }
                add(work, "other worker", 1);
            } else {
                other++;
            }
        }
    }

    private static final class Phase {
        final String name;
        final Instant start, end;
        final boolean scored;
        final List<Interval> frames = new ArrayList<>(), gc = new ArrayList<>(), compile = new ArrayList<>();
        List<Interval> tail = List.of();
        final List<Hitch> hitches = new ArrayList<>();
        final Map<String, Long> leaf = new HashMap<>(), levelLeaf = new HashMap<>(), ownedStacks = new HashMap<>();
        final Map<String, Long> tailStacks = new HashMap<>(), tailAllocations = new HashMap<>(), posePushes = new HashMap<>();
        final Map<String, Long> driverStacks = new HashMap<>(), allocationStacks = new HashMap<>();
        final Map<String, Long> javaStacks = new HashMap<>();
        final Map<String, Long> stageSamples = new HashMap<>(), stageAllocations = new HashMap<>();
        final Map<String, Long> allocations = new HashMap<>(), ownedAllocations = new HashMap<>();
        final Map<String, Long> compilationSites = new HashMap<>(), deoptimizations = new HashMap<>();
        int javaSamples, nativeSamples, allocationSamples, pauses, compilations, c2Compilations, renderDeopts;
        long frameNs, allocatedWeight, pausedNs, compilationNs;

        Phase(String name, Instant start, Instant end, boolean scored) {
            this.name = name;
            this.start = start;
            this.end = end;
            this.scored = scored;
        }

        boolean contains(RecordedEvent event) {
            return !event.getStartTime().isBefore(start) && event.getStartTime().isBefore(end);
        }

        void frame(int id, long duration) {
            long begin = frameNs;
            frameNs += duration;
            Interval span = new Interval(begin, frameNs);
            frames.add(span);
            if (duration > 50_000_000L) hitches.add(new Hitch(id, span));
        }

        void selectTail() {
            tail = frames.stream().sorted(Comparator.comparingLong(Interval::duration).reversed())
                    .limit((frames.size() + 99) / 100).sorted(Comparator.comparingLong(Interval::begin)).toList();
            hitches.sort(Comparator.<Hitch>comparingLong(h -> h.span.duration()).reversed());
            if (hitches.size() > 10) hitches.subList(10, hitches.size()).clear();
        }

        void hitchSample(long at, boolean render, RecordedThread thread, List<RecordedFrame> stack) {
            for (Hitch hitch : hitches) {
                if (at >= hitch.span.begin && at < hitch.span.end) {
                    hitch.observe(render, thread, stack);
                    break;
                }
            }
        }

        boolean inTail(long at) {
            int lo = 0, hi = tail.size();
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (tail.get(mid).end <= at) lo = mid + 1;
                else hi = mid;
            }
            return lo < tail.size() && tail.get(lo).begin <= at;
        }

        void interval(String type, RecordedEvent event) {
            Instant begin = event.getStartTime(), finish = event.getEndTime();
            if (!finish.isAfter(start) || !begin.isBefore(end)) return;
            long from = Math.max(0, Duration.between(start, begin).toNanos());
            long to = Duration.between(start, finish.isAfter(end) ? end : finish).toNanos();
            if (type.equals("jdk.GCPhasePause")) {
                pauses++;
                pausedNs += to - from;
                if (scored) gc.add(new Interval(from, to));
            } else {
                compilations++;
                compilationNs += to - from;
                short level = event.getShort("compileLevel");
                if (level == 4) c2Compilations++;
                String site = method(event.getValue("method"));
                add(compilationSites, "level " + level + " " + site, to - from);
                if (scored) compile.add(new Interval(from, to));
            }
        }

        void deoptimize(RecordedEvent event) {
            renderDeopts++;
            add(deoptimizations, method(event.getValue("method")) + " [" + event.getString("reason") + "]", 1);
        }

        void execution(String type, List<RecordedFrame> stack, boolean slow) {
            if (type.equals("jdk.ExecutionSample")) javaSamples++;
            else nativeSamples++;
            String top = method(stack.getFirst().getMethod());
            add(leaf, top, 1);
            if (slow) add(tailStacks, callers(stack, 6), 1);
            if (top.startsWith("org.lwjgl.opengl.") || top.startsWith("org.lwjgl.system.")) {
                add(driverStacks, callers(stack, 7), 1);
            } else {
                add(javaStacks, callers(stack, 6), 1);
            }
            boolean level = false;
            String sampledStage = null;
            var seen = new HashSet<String>();
            for (RecordedFrame frame : stack) {
                String name = method(frame.getMethod());
                level |= name.startsWith(LEVEL + ".");
                if (sampledStage == null) sampledStage = stage(name);
                if (owned(name) && seen.add(name)) add(ownedStacks, name, 1);
            }
            if (level) add(levelLeaf, top, 1);
            if (sampledStage != null) add(stageSamples, sampledStage, 1);
        }

        void allocation(String type, long weight, List<RecordedFrame> stack, boolean slow) {
            allocationSamples++;
            allocatedWeight += weight;
            String site = type + " via " + method(stack.getFirst().getMethod());
            add(allocations, site, weight);
            if (slow) add(tailAllocations, site, weight);
            add(allocationStacks, type + " via " + callers(stack, 5), weight);
            String origin = allocationOrigin(stack);
            if (origin != null) add(ownedAllocations, site + " in " + origin, weight);
            boolean push = false;
            for (RecordedFrame frame : stack) {
                String name = method(frame.getMethod());
                // A NEW wrapper can bury the actual caller underneath several bridge frames.
                if (push && !name.contains("mixinextras$bridge") && !name.contains("$$Lambda")) {
                    add(posePushes, name, weight);
                    push = false;
                }
                if (name.equals("com.mojang.blaze3d.vertex.PoseStack.pushPose")) push = true;
                String sampledStage = stage(name);
                if (sampledStage != null) {
                    add(stageAllocations, sampledStage, weight);
                    break;
                }
            }
        }

        void print() {
            System.out.printf(Locale.ROOT,
                    "%s  %.3fs  JIT events %d (C2 %d, %.1f summed ms)  render-thread deopts %d  GC pauses %d (%.3f ms overlap)%n",
                    name, Duration.between(start, end).toMillis() / 1000.0, compilations, c2Compilations,
                    compilationNs / 1e6, renderDeopts, pauses, pausedNs / 1e6);
            ProfileReport.print("JIT methods (compiler-thread time overlap in ns)", compilationSites, scored ? 8 : 3);
            ProfileReport.print("Render-thread deoptimizations (events)", deoptimizations, 8);
            if (!scored) return;
            System.out.printf(Locale.ROOT, "  Java/native samples %d/%d  allocation samples %d (%,d weighted bytes)%n",
                    javaSamples, nativeSamples, allocationSamples, allocatedWeight);
            ProfileReport.print("Render-thread top frames (samples)", leaf, 12);
            ProfileReport.print("Top frames with LevelRenderer in stack (samples)", levelLeaf, 12);
            ProfileReport.print("GL/JNI leaf and callers (samples)", driverStacks, 10);
            ProfileReport.print("Non-driver leaf and callers (samples)", javaStacks, 12);
            ProfileReport.print("Render-thread stages (samples)", stageSamples, 16);
            ProfileReport.print("Host/Core stack frames (inclusive samples)", ownedStacks, 16);
            ProfileReport.print("Render-thread allocations (sample weight in bytes)", allocations, 10);
            ProfileReport.print("Allocation leaf and callers (sample weight in bytes)", allocationStacks, 12);
            ProfileReport.print("Stage allocations (sample weight in bytes)", stageAllocations, 16);
            ProfileReport.print("Host/Core allocation origins (sample weight in bytes)", ownedAllocations, 12);
            ProfileReport.print("PoseStack.pushPose callers (sample weight in bytes)", posePushes, 8);
            int tailCount = tail.size();
            if (tailCount == 0) return;
            ProfileReport.print("Worst 1% of frames, ~1ms anchor (samples)", tailStacks, 8);
            ProfileReport.print("Worst 1% of frames, ~1ms anchor (allocation weight in bytes)", tailAllocations, 8);
            for (Hitch hitch : hitches) {
                System.out.printf(Locale.ROOT,
                        "  Hitch frame %d at %.3fs: %.2fms; GC %.2fms; summed JIT %.2fms; samples render/Worker-Main/other %d/%d/%d %s%n",
                        hitch.frame, hitch.span.begin / 1e9, hitch.span.duration() / 1e6, hitch.span.overlapNs(gc) / 1e6,
                        hitch.span.overlapNs(compile) / 1e6, hitch.render, hitch.workers, hitch.other, hitch.work);
            }
            System.out.printf(Locale.ROOT,
                    "  Event overlap, ~1ms wall-clock anchor  worst 1%%: GC %d/%d, JIT %d/%d  all: GC %d/%d, JIT %d/%d%n",
                    touched(tail, gc), tailCount, touched(tail, compile), tailCount,
                    touched(frames, gc), frames.size(), touched(frames, compile), frames.size());
        }

        private static long touched(List<Interval> frames, List<Interval> events) {
            return frames.stream().filter(frame -> events.stream().anyMatch(frame::overlaps)).count();
        }

        private static String callers(List<RecordedFrame> stack, int depth) {
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < Math.min(stack.size(), depth); i++) {
                var frame = stack.get(i);
                String owner = frame.getMethod().getType().getName();
                if (i > 0) result.append(" <- ");
                result.append(owner, owner.lastIndexOf('.') + 1, owner.length())
                        .append('.').append(frame.getMethod().getName()).append(':').append(frame.getLineNumber());
            }
            return result.toString();
        }
    }
}
