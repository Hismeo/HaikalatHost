package com.haikalat.host.renderer.terrain;

/**
 * Accounts in vertex units. Reserve a small floor for each active layer. The rest is pooled:
 * visible requests can borrow unused shares, while pre-visibility uploads also leave room for
 * the other layers' recent visible demand. A denied upload follows vanilla at the same call site.
 */
final class LayerBudget {
    private final int capacity, floor;
    private final int[] live, target;
    private final long[] demand, scans, last;
    private int used;
    private long rejected, peakDemand;

    LayerBudget(int initial, int capacity, int layers) {
        if (layers <= 0 || layers > 4 || initial < layers || initial > capacity)
            throw new IllegalArgumentException("Invalid geometry budget");
        this.capacity = capacity;
        floor = Math.max(1, initial / (8 * layers));
        live = new int[layers];
        target = new int[layers];
        demand = new long[layers];
        scans = new long[layers];
        last = new long[layers];
        for (int i = 0; i < layers; i++) target[i] = floor;
    }

    int floor() { return floor; }
    int layers() { return live.length; }
    int target(int layer) { return target[layer]; }
    int live(int layer) { return live[layer]; }
    int used() { return used; }
    long rejected() { return rejected; }
    long peakDemand() { return peakDemand; }

    int largestResidentLayer() {
        int largest = 0;
        for (int i = 1; i < live.length; i++) if (live[i] > live[largest]) largest = i;
        return largest;
    }

    void observe(int layer, int units) { scans[layer] += units; }
    void replay(int layer) { scans[layer] = Math.max(scans[layer], last[layer]); }

    void nextFrame() {
        long total = 0, excess = 0;
        for (int i = 0; i < live.length; i++) {
            total += scans[i];
            // Respond immediately to increases and decay a vanished pass over several frames.
            demand[i] = Math.max(scans[i], demand[i] * 7 / 8);
            excess += Math.max(0L, demand[i] - floor);
            last[i] = scans[i];
            scans[i] = 0;
        }
        peakDemand = Math.max(peakDemand, total);
        int shared = capacity - floor * live.length;
        for (int i = 0; i < live.length; i++) {
            long need = Math.max(0L, demand[i] - floor);
            target[i] = floor + (int) (excess > shared ? need * shared / excess : need);
        }
    }

    boolean allows(int layer, int units, boolean speculative) {
        int spare = capacity - used - units;
        for (int i = 0; i < live.length; i++) {
            if (i != layer) spare -= Math.max(0, (speculative ? target[i] : floor) - live[i]);
        }
        if (spare >= 0) return true;
        rejected++;
        return false;
    }

    void acquire(int layer, int units) {
        live[layer] += units;
        used += units;
    }

    void release(int layer, int units) {
        live[layer] -= units;
        used -= units;
        if (live[layer] < 0) throw new IllegalStateException("Releasing non-resident terrain");
    }
}
