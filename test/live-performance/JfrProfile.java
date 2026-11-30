import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;

/** Usage: Java 21+ java test/live-performance/JfrProfile.java <completed diagnostic client directory> [render-thread-id]. */
public class JfrProfile {
    record Key(String phase, String metric, String method) {}

    private static void add(Map<Key, Long> totals, String phase, String metric, String method, long weight) {
        totals.merge(new Key(phase, metric, method), weight, Long::sum);
    }

    private static String method(RecordedFrame frame) {
        return frame.getMethod().getType().getName() + "." + frame.getMethod().getName();
    }

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[0]);
        var properties = new Properties();
        try (var input = Files.newBufferedReader(directory.resolve("result.properties"))) { properties.load(input); }
        String id = args.length > 1 ? args[1] : properties.getProperty("render_thread_id");
        if (id == null) throw new IllegalArgumentException("Result has no render thread ID; pass the verified ID as the second argument");
        long renderThread = Long.parseLong(id);
        Map<Key, Long> totals = new HashMap<>();
        String[] phases = properties.getProperty("phases", "fixed,turn").split(",");
        long[] start = new long[phases.length], end = new long[phases.length];
        for (int i = 0; i < phases.length; i++) {
            start[i] = Long.parseLong(properties.getProperty(phases[i] + ".start_epoch_ms"));
            end[i] = Long.parseLong(properties.getProperty(phases[i] + ".end_epoch_ms"));
        }
        try (var recording = new RecordingFile(directory.resolve("profile.jfr"))) {
            while (recording.hasMoreEvents()) {
                var e = recording.readEvent();
                String event = e.getEventType().getName();
                boolean alloc = event.equals("jdk.ObjectAllocationSample");
                if (!alloc && !event.equals("jdk.ExecutionSample") && !event.equals("jdk.NativeMethodSample")) continue;
                var thread = alloc ? e.getThread() : e.getThread("sampledThread");
                if (thread == null || thread.getJavaThreadId() != renderThread) continue;
                long time = e.getStartTime().toEpochMilli();
                String phase = null;
                for (int i = 0; i < phases.length; i++) if (time >= start[i] && time < end[i]) phase = phases[i];
                if (phase == null || e.getStackTrace() == null || e.getStackTrace().getFrames().isEmpty()) continue;
                var frames = e.getStackTrace().getFrames();
                if (alloc) {
                    long weight = e.getLong("weight");
                    var allocated = e.getClass("objectClass");
                    String site = frames.stream().map(JfrProfile::method).filter(n -> n.startsWith("net.minecraft.")
                                    || n.startsWith("com.haikalat.") || n.startsWith("com.mojang.")
                                    || n.startsWith("com.kaleblangley."))
                            .findFirst().orElseGet(() -> method(frames.getFirst()));
                    add(totals, phase, "allocation_type_sample_weight", allocated.getName(), weight);
                    add(totals, phase, "allocation_site_sample_weight", site, weight);
                } else {
                    add(totals, phase, event + "_leaf", method(frames.getFirst()), 1);
                    var distinct = new HashSet<String>();
                    for (var frame : frames) if (distinct.add(method(frame))) add(totals, phase, event + "_inclusive", method(frame), 1);
                }
            }
        }
        if (totals.isEmpty()) throw new IllegalStateException("No JFR samples for the verified thread and time windows");
        try (var out = Files.newBufferedWriter(directory.resolve("hotspots.csv"))) {
            out.write("phase,metric,method_or_type,weight_or_samples\n");
            for (var item : totals.entrySet().stream().sorted(Map.Entry.<Key, Long>comparingByValue().reversed()).toList()) {
                var key = item.getKey();
                out.write(key.phase + "," + key.metric + "," + key.method + "," + item.getValue() + "\n");
            }
        }
    }
}
