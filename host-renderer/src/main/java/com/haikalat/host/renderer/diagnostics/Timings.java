package com.haikalat.host.renderer.diagnostics;

import java.util.Arrays;

/** Bounded exact observations of the most recent 32768 operations. Sorted only on a diagnostic request. */
public final class Timings {
    private long[] data;
    private long count;
    private long total;
    private long markedCount, markedTotal;

    public void add(long value) {
        if (value < 0) throw new IllegalArgumentException("Negative duration");
        if (data == null) data = new long[512];
        else if (count == data.length && data.length < 32768) data = Arrays.copyOf(data, data.length * 2);
        data[(int)(count++ & (data.length - 1))] = value;
        total += value;
    }

    public long count() { return count; }
    public long total() { return total; }

    public void mark() {
        markedCount = count;
        markedTotal = total;
    }

    record Cursor(long count, long total) {}
    Cursor cursor() { return new Cursor(count,total); }
    String between(String name, Cursor first, Cursor end) {
        if (end.count > count || end.count < first.count) throw new IllegalArgumentException("Bad timing window");
        return report(name,end.count,end.count-first.count,end.total-first.total);
    }

    public String report(String name) { return report(name, count, count, total); }
    public String sinceMark(String name) { return report(name, count, count - markedCount, total - markedTotal); }

    private String report(String name, long end, long samples, long elapsed) {
        if (samples == 0) return " " + name + "Count=0";
        String summary = " " + name + "Count=" + samples + " " + name + "Ns=" + elapsed;
        int length = (int)Math.min(samples,Math.max(0,end - (count - data.length)));
        if (length<samples) summary += " " + name + "Retained=" + length;
        if (length==0) return summary;
        long[] copy = new long[length];
        int first = (int)((end - length) & (data.length-1));
        int head = Math.min(length, data.length-first);
        System.arraycopy(data, first, copy, 0, head);
        if (head < length) System.arraycopy(data, 0, copy, head, length-head);
        Arrays.sort(copy);
        return summary
                + " " + name + "P50Ns=" + copy[(copy.length - 1) / 2]
                + " " + name + "P95Ns=" + copy[(95 * copy.length - 1) / 100];
    }
}
