package com.haikalat.check.performance;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.Objects;
import java.util.Properties;

/** Sample only at settled waypoints. No worker hooks, profiler, or per-frame allocations. */
final class MeshWorkers {
    private final Properties totals = new Properties();
    private long[] previousIds;
    private long previousBytes, previousCpu;

    void sample(int leg) {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported() || !bean.isThreadAllocatedMemoryEnabled()) return;
        long[] ids = Arrays.stream(bean.getThreadInfo(bean.getAllThreadIds(),0))
                .filter(Objects::nonNull).filter(t -> t.getThreadName().startsWith("Host-mesh-"))
                .mapToLong(ThreadInfo::getThreadId).sorted().toArray();
        if (ids.length == 0) {
            previousIds = null;
            return;
        }
        long bytes = 0;
        for (long allocated : bean.getThreadAllocatedBytes(ids)) {
            if (allocated < 0) {
                previousIds = null;
                return;
            }
            bytes += allocated;
        }
        long cpu = 0;
        if (!bean.isThreadCpuTimeSupported() || !bean.isThreadCpuTimeEnabled()) cpu = -1;
        else for (long id : ids) {
            long time = bean.getThreadCpuTime(id);
            if (time < 0) {
                cpu = -1;
                break;
            }
            cpu += time;
        }
        // A resized, restarted or absent pool is not comparable. Never count a replacement
        // thread's startup or silently coerce an unavailable counter to zero.
        if (leg > 0 && Arrays.equals(ids,previousIds) && bytes >= previousBytes) {
            String key = "traverse.mesh.leg" + leg + ".";
            totals.setProperty(key+"workers",Integer.toString(ids.length));
            totals.setProperty(key+"allocatedBytes",Long.toString(bytes-previousBytes));
            if (previousCpu >= 0 && cpu >= previousCpu)
                totals.setProperty(key+"cpuNs",Long.toString(cpu-previousCpu));
        }
        previousIds = ids;
        previousBytes = bytes;
        previousCpu = cpu;
    }

    void save(Properties result) { result.putAll(totals); }
}
