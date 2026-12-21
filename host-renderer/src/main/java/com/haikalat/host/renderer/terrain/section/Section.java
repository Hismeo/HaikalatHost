package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.terrain.mesh.BorderMesh;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;

/** Render-thread identity. Only the volatile ticket is read by a build worker. */
public final class Section {
    public final int x, y, z;
    private Section west, east, north, south, down, up;
    final SectionPublication.Column flags;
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
    public int frustumStamp;
    public boolean inFrustum;
    public long indexUpdates;
    public long connectivity;
    public long[] local = SectionMesh.NO_ENTITIES, global = SectionMesh.NO_ENTITIES;
    public Slice mesh;
    private int layerMask;
    // A new snapshot can be in flight while its missing columns arrive.
    public BorderMesh border;
    public int awaitingColumns, borderChanges;

    public void clearBorder() {
        border = null;
        awaitingColumns = borderChanges = 0;
    }

    Section(int x, int y, int z) {
        this(x, y, z, null);
    }

    Section(int x, int y, int z, SectionPublication.Column flags) {
        this.x=x; this.y=y; this.z=z;
        this.flags = flags;
    }

    /** Links change only when a column enters or leaves the store, never on a camera step. */
    void link(Section below, Section w, Section e, Section n, Section s) {
        down = below;
        west = w;
        east = e;
        north = n;
        south = s;
        if (below != null) below.up = this;
        if (w != null) w.east = this;
        if (e != null) e.west = this;
        if (n != null) n.south = this;
        if (s != null) s.north = this;
    }

    public Section adjacent(Face face) {
        return switch (face) {
            case WEST -> west;
            case EAST -> east;
            case NORTH -> north;
            case SOUTH -> south;
            case DOWN -> down;
            case UP -> up;
        };
    }

    public void select(int row) {
        boolean changed = (this.row < 0) != (row < 0);
        this.row = row;
        if (changed && alive && compiled && flags != null) flags.set(y, row >= 0);
    }

    /** Membership belongs to a published mesh, not to its changing traversal row. */
    void installMesh(Slice next) {
        int mask=0;
        if (next!=null) for (int i=0;i<Layer.COUNT;i++) {
            if (next.present(i)) mask|=1<<i;
        }
        mesh=next;
        layerMask=mask;
    }

    public int layerMask() { return layerMask; }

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

    public void finishBuild() {
        dirty = urgent = false;
        inFlight = blockedAt = 0;
    }

    void invalidate() {
        revision++;
        alive = false;
        if (west != null) west.east = null;
        if (east != null) east.west = null;
        if (north != null) north.south = null;
        if (south != null) south.north = null;
        // Vertical neighbors leave as part of the same column. A stale worker
        // ticket must not retain that column or any of the remaining world.
        west = east = north = south = down = up = null;
        clearBorder();
        installMesh(null);
        row = -1;
    }
}
