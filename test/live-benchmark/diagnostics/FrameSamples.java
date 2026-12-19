import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import jdk.jfr.consumer.RecordingFile;
import jdk.jfr.consumer.RecordedThread;

/** Attribute render-thread samples to one interval. Sample counts are not exclusive durations. */
class FrameSamples {
    private static long epoch(Instant time) {
        return time.getEpochSecond() * 1_000_000_000L + time.getNano();
    }

    public static void main(String[] args) throws Exception {
        long start = Long.parseLong(args[1]), end = Long.parseLong(args[2]), threadId = Long.parseLong(args[3]);
        var stacks = new HashMap<String,Integer>();
        try (var r = new RecordingFile(Path.of(args[0]))) {
            while (r.hasMoreEvents()) {
                var event = r.readEvent();
                long time = epoch(event.getStartTime());
                if (time >= end || epoch(event.getEndTime()) < start) continue;
                String kind = event.getEventType().getName();
                if (kind.equals("jdk.GCPhasePause")) {
                    System.out.printf("  GC pause at %.3f ms, duration %.3f ms%n",
                            (time-start)/1e6, event.getDuration().toNanos()/1e6);
                }
                RecordedThread thread = event.hasField("sampledThread") ? event.getThread("sampledThread") : event.getThread();
                if (thread == null || thread.getJavaThreadId() != threadId) continue;
                if (kind.equals("haikalat.WorldSpan")) {
                    System.out.printf("  %s %s at %.3f ms, duration %.3f ms%n",event.getString("pass"),
                            event.getString("op"),(time-start)/1e6,event.getDuration().toNanos()/1e6);
                    continue;
                }
                if (!kind.equals("jdk.NativeMethodSample") && !kind.equals("jdk.ExecutionSample")) continue;
                var trace = event.getStackTrace();
                if (trace == null) continue;
                String stack = trace.getFrames().stream().filter(f -> f.getMethod() != null).limit(12).map(f -> {
                    String name = f.getMethod().getType().getName();
                    return name.substring(name.lastIndexOf('.') + 1)+"."+f.getMethod().getName()+":"+f.getLineNumber();
                }).collect(Collectors.joining(" <- "));
                stacks.merge(stack,1,Integer::sum);
            }
        }
        System.out.println("Render-thread JFR samples: "+stacks.values().stream().mapToInt(Integer::intValue).sum());
        stacks.entrySet().stream().sorted(Map.Entry.comparingByValue(Comparator.reverseOrder())).limit(8)
                .forEach(e -> System.out.println("  "+e.getValue()+" x "+e.getKey()));
    }
}
