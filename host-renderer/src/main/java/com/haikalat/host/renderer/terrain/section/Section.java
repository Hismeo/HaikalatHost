package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;

/** Render-thread identity. Only the volatile ticket is read by a build worker. */
public final class Section {
    public final int x, y, z;
    public volatile long revision = 1;
    public long inFlight, markedAt, blockedAt, publication, readyAt, captureAt;
    private long lastBlocked, lightNanos, notifiedAt;
    private int missingColumns;
    private Arrival arrival;

    /** All columns observed between two scheduling opportunities share two timestamps. */
    public static final class Arrival {
        private long frame, schedule;
        public void scheduled(long frame, long schedule) {
            this.frame = frame;
            this.schedule = schedule;
        }
    }
    private boolean waitingForLight;
    public boolean alive = true, compiled, dirty = true, urgent;
    public int visit, entrances, blockedDirections, row = -1, priority, queuedRow = -1;
    public long indexUpdates;
    public long connectivity;
    public long[] local = SectionMesh.NO_ENTITIES, global = SectionMesh.NO_ENTITIES;
    public Slice mesh;

    Section(int x, int y, int z) {
        this.x=x; this.y=y; this.z=z;
    }

    public double distance(double eyeX, double eyeY, double eyeZ) {
        double a = (x*16+8) - eyeX, b = (y*16+8) - eyeY, c = (z*16+8) - eyeZ;
        return a*a + b*b + c*c;
    }

    public boolean current(long ticket) { return alive && ticket == revision && ticket == inFlight; }

    /** Charge each interval to its last observed blocker. Includes latency until the next check. */
    public void blocked(long now, int missing) {
        boolean light = missing == 0;
        missingColumns = missing;
        notifiedAt = 0;
        arrival = null;
        if (blockedAt == 0) {
            blockedAt = now;
            lightNanos = 0;
        } else if (waitingForLight) {
            lightNanos += now - lastBlocked;
        }
        lastBlocked = now;
        waitingForLight = light;
    }

    /** The last failed check bounds the delay before a ready section was retried.
     * The gap also includes time when the final missing input was still unavailable. */
    public long retryWindow(long captureStart) {
        return blockedAt == 0 ? 0 : captureStart - lastBlocked;
    }

    /** Observe the last outstanding column, but still ask the source again before capture. */
    public void columnArrived(int direction, long now, Arrival wave) {
        if ((missingColumns & direction) == 0) return;
        missingColumns &= ~direction;
        if (missingColumns == 0) {
            arrival = wave;
            notifiedAt = now;
        }
    }

    public boolean lastMissingNeighbor() { return blockedAt != 0 && !waitingForLight; }
    public boolean missingNeighbor(int direction) { return lastMissingNeighbor() && (missingColumns & direction) != 0; }
    public boolean neighborsArrived() { return lastMissingNeighbor() && notifiedAt != 0; }
    public long notificationDelay(long captureStart) {
        return neighborsArrived() ? captureStart - notifiedAt : -1;
    }

    /** A mod may publish columns inside the current frame, even from a capture callback. */
    public long beforeFrame(long captureStart) {
        if (arrival.frame == 0 || arrival.schedule > captureStart) return 0;
        return Math.clamp(arrival.frame,notifiedAt,captureStart) - notifiedAt;
    }

    public long afterSchedule(long captureStart) {
        if (arrival.schedule == 0 || arrival.schedule > captureStart) return captureStart - notifiedAt;
        return captureStart - Math.clamp(arrival.schedule,notifiedAt,captureStart);
    }

    public long lightWait(long now) {
        if (blockedAt == 0) return 0;
        return lightNanos + (waitingForLight ? now - lastBlocked : 0);
    }

    public void mark(boolean fromPlayer, long now) {
        if (!alive) return;
        if (!dirty || revision == inFlight) {
            revision++;
            markedAt = row < 0 ? 0 : now;
            blockedAt = 0;
        }
        dirty = true;
        urgent |= fromPlayer;
    }

    void invalidate() {
        revision++;
        alive = false;
        mesh = null;
        row = -1;
    }
}
