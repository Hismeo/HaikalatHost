package com.haikalat.check.performance;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.locks.LockSupport;

/** Diagnostic only: sample our render thread inside long GL calls, without suspending it. */
public final class WinThreadStateTrace {
    private static final int SYSTEM_PROCESS_INFORMATION = 5;
    private static final int STATUS_INFO_LENGTH_MISMATCH = 0xC0000004;
    // x64 layout from WinSDK winternl.h. The sampler is gated to this ABI and checked against a known wait and spin.
    private static final int PROCESS_BYTES = 256, PID_OFFSET = 80;
    private static final int THREAD_BYTES = 80, TID_OFFSET = 48, STATE_OFFSET = 68, REASON_OFFSET = 72;
    private static final int CAPACITY = 16_384;
    private static final long LONG_CALL_NS = 2_000_000L, POLL_NS = 1_000_000L;
    private static final int SPIN = -1, SLEEP = -2;

    private final long pid = ProcessHandle.current().pid();
    private final long tid = Integer.toUnsignedLong(Native.load("kernel32", Kernel.class).GetCurrentThreadId());
    private final Thread render = Thread.currentThread();
    private final Thread sampler = new Thread(this::sample, "Host GL wait state sampler");
    private final long[][] samples = new long[8][CAPACITY];
    private final long[][] durations = new long[5][CAPACITY];
    private int sampleCount, durationCount, droppedSamples, droppedDurations;
    private volatile long activeId;
    private volatile boolean stop;
    private long id, start;
    private int frame, path;
    private Throwable failed;

    private WinThreadStateTrace() { sampler.setDaemon(true); }

    public interface Kernel extends Library { int GetCurrentThreadId(); }
    public interface Nt extends Library {
        int NtQuerySystemInformation(int kind, Pointer data, int bytes, IntByReference written);
    }

    public static WinThreadStateTrace start() {
        if (!Platform.isWindows() || Native.POINTER_SIZE != Long.BYTES) {
            throw new UnsupportedOperationException("Thread-state probe is for the Windows x64 client");
        }
        var trace = new WinThreadStateTrace();
        trace.sampler.start();
        return trace;
    }

    public void begin(int frame, int path) {
        if (Thread.currentThread() != render || activeId != 0) {
            throw new IllegalStateException("Thread-state probe needs non-nested render-thread calls");
        }
        this.frame = frame;
        this.path = path;
        this.start = System.nanoTime();
        activeId = ++id;
    }

    public void end() {
        long callId = activeId;
        if (callId == 0) throw new IllegalStateException("Thread-state probe call not active");
        activeId = 0;
        long elapsed = System.nanoTime() - start;
        if (elapsed < LONG_CALL_NS) return;
        if (durationCount == CAPACITY) { droppedDurations++; return; }
        int at = durationCount++;
        durations[0][at] = callId;
        durations[1][at] = frame;
        durations[2][at] = path;
        durations[3][at] = start;
        durations[4][at] = elapsed;
    }

    private void sample() {
        try (var source = new ThreadInformation(pid, tid)) {
            while (!stop) {
                long current = activeId;
                if (current != 0) {
                    long entered = start;
                    int currentFrame = frame, currentPath = path;
                    long before = System.nanoTime();
                    if (before - entered >= LONG_CALL_NS && activeId == current) {
                        long state = source.read();
                        long after = System.nanoTime();
                        // Accept only samples where the entire query was made during the same GL call.
                        if (activeId == current && state != -1) {
                            if (sampleCount == CAPACITY) droppedSamples++;
                            else {
                                int at = sampleCount++;
                                samples[0][at] = current;
                                samples[1][at] = currentFrame;
                                samples[2][at] = currentPath;
                                samples[3][at] = before;
                                samples[4][at] = after;
                                samples[5][at] = before - entered;
                                samples[6][at] = state >>> 32;
                                samples[7][at] = state & 0xffff_ffffL;
                            }
                        }
                    }
                }
                LockSupport.parkNanos(POLL_NS);
            }
        } catch (Throwable error) {
            failed = error;
        }
    }

    public void calibrate() throws InterruptedException {
        // Calibrate only outside the benchmark. These labels must not be mistaken for GL waits.
        for (int round = 0; round < 2; round++) {
            begin(-1, SLEEP);
            try { Thread.sleep(125); } finally { end(); }
            begin(-1, SPIN);
            try {
                long deadline = System.nanoTime() + 100_000_000L;
                while (System.nanoTime() - deadline < 0) Thread.onSpinWait();
            } finally { end(); }
        }
    }

    public void finish(Path folder) throws IOException, InterruptedException {
        if (Thread.currentThread() != render || activeId != 0) throw new IllegalStateException("Active or foreign trace");
        stop = true;
        LockSupport.unpark(sampler);
        sampler.join(5_000);
        if (sampler.isAlive()) throw new IOException("Windows thread-state sampler did not stop");
        if (failed != null) throw new IOException("Windows thread-state sampler failed", failed);
        long observedSleep = 0, observedSpin = 0;
        for (int i = 0; i < sampleCount; i++) {
            if (samples[2][i] == SLEEP && samples[6][i] == 5) observedSleep++;
            if (samples[2][i] == SPIN && samples[6][i] == 2) observedSpin++;
        }
        write(folder.resolve("thread-state.csv"), "call,frame,path,query_begin_ns,query_end_ns,after_call_start_ns,state,wait_reason",
                samples, sampleCount);
        write(folder.resolve("thread-state-calls.csv"), "call,frame,path,call_begin_ns,wall_ns", durations, durationCount);
        Files.writeString(folder.resolve("thread-state.properties"), "pid=" + pid + "\ntid=" + tid
                + "\nsamples=" + sampleCount + "\nlong_calls=" + durationCount
                + "\ndropped_samples=" + droppedSamples + "\ndropped_calls=" + droppedDurations
                + "\ncalibration_sleep_waiting=" + observedSleep + "\ncalibration_spin_running=" + observedSpin + "\n");
        if (observedSleep < 2 || observedSpin < 2 || droppedSamples != 0 || droppedDurations != 0) {
            throw new IOException("Cannot interpret Windows scheduler samples: failed calibration or dropped observations");
        }
    }

    private static void write(Path file, String header, long[][] data, int rows) throws IOException {
        try (var out = Files.newBufferedWriter(file)) {
            out.write(header);
            for (int i = 0; i < rows; i++) {
                out.newLine();
                for (int col = 0; col < data.length; col++) {
                    if (col > 0) out.write(',');
                    out.write(Long.toString(data[col][i]));
                }
            }
            out.newLine();
        }
    }

    private static final class ThreadInformation implements AutoCloseable {
        private final Nt nt = Native.load("ntdll", Nt.class);
        private final IntByReference written = new IntByReference();
        private final long pid, tid;
        private Memory data = new Memory(2L << 20);

        private ThreadInformation(long pid, long tid) { this.pid = pid; this.tid = tid; }

        long read() {
            int status = nt.NtQuerySystemInformation(SYSTEM_PROCESS_INFORMATION, data, (int) data.size(), written);
            while (status == STATUS_INFO_LENGTH_MISMATCH) {
                long next = Math.max(data.size() * 2, written.getValue());
                if (next > 32L << 20) throw new IllegalStateException("Unexpected process information length " + next);
                var replacement = new Memory(next);
                data.close();
                data = replacement;
                status = nt.NtQuerySystemInformation(SYSTEM_PROCESS_INFORMATION, data, (int) data.size(), written);
            }
            if (status != 0) throw new IllegalStateException("NtQuerySystemInformation status " + Integer.toHexString(status));
            long length = written.getValue();
            if (length < PROCESS_BYTES || length > data.size()) throw new IllegalStateException("Bad process information length " + length);
            for (long p = 0; p + PROCESS_BYTES <= length; ) {
                long step = Integer.toUnsignedLong(data.getInt(p));
                long end = step == 0 ? length : p + step;
                if (end < p + PROCESS_BYTES || end > length) throw new IllegalStateException("Bad process entry size " + step);
                if (data.getLong(p + PID_OFFSET) == pid) {
                    long base = p + PROCESS_BYTES, count = Integer.toUnsignedLong(data.getInt(p + Integer.BYTES));
                    if (count * THREAD_BYTES > end - base) throw new IllegalStateException("Bad thread record count " + count);
                    for (long i = 0; i < count; i++) {
                        long t = base + i * THREAD_BYTES;
                        if (data.getLong(t + TID_OFFSET) != tid) continue;
                        return (long) data.getInt(t + STATE_OFFSET) << 32 | Integer.toUnsignedLong(data.getInt(t + REASON_OFFSET));
                    }
                    return -1;
                }
                if (step == 0) break;
                p = end;
            }
            return -1;
        }

        @Override public void close() { data.close(); }
    }

    public static void main(String[] args) throws Exception {
        var trace = start();
        trace.calibrate();
        trace.finish(Path.of(args[0]));
    }
}
