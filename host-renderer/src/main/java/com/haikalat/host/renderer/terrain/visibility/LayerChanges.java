package com.haikalat.host.renderer.terrain.visibility;

/** Change log for the one resident table consuming a terrain layer. Changes that alter row
 * membership or order require remapping. Large edits fall back to one contiguous upload. */
public final class LayerChanges {
    public static final int MAX_PATCHES=16;
    private final int[] rows=new int[MAX_PATCHES];
    private long revision, base=-1;
    private int size;

    void reordered(boolean contentChanged) {
        if (contentChanged) revision++;
        base=-1;
        size=0;
    }

    void replace(int row,boolean before,boolean after) {
        if (!before && !after) return;
        revision++;
        if (base<0) return;
        if (before!=after) {
            reordered(false);
            return;
        }
        for (int i=0;i<size;i++) if (rows[i]==row) return;
        if (size==MAX_PATCHES) reordered(false);
        else rows[size++]=row;
    }

    public long revision() { return revision; }
    public int row(int i) { return rows[i]; }
    public int editsSince(long version) { return base>=0 && version==base ? size : 0; }

    /** Call only after the corresponding upload completed successfully. */
    public long applied() {
        size=0;
        return base=revision;
    }
}
