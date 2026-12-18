package com.haikalat.host.renderer.diagnostics;

/** Actual GPU slot use, independent of the number of world stages or partial submits. */
public final class StreamStats {
    public long issued, completed, waits, waitNs, timeouts;
    public long shared, pendingPeak;
    public long writes, bytes, peak, spills, spillBytes, slotA, slotB;

    public String report() {
        return " slotA=" + slotA + " slotB=" + slotB + " slotIssued=" + issued + " slotComplete=" + completed
                + " slotWaits=" + waits + " slotWaitNs=" + waitNs + " slotTimeouts=" + timeouts
                + " slotShared=" + shared + " slotPendingPeak=" + pendingPeak
                + " slotWrites=" + writes + " slotBytes=" + bytes + " slotPeak=" + peak
                + " slotSpills=" + spills + " slotSpillBytes=" + spillBytes;
    }
}
