package com.haikalat.host.renderer.api.output;

/** Snapshot for diagnostics only. Origins are in blocks. Publication IDs survive slot reuse. */
public record SectionView(int x, int y, int z, long publication, boolean dirty, int solid, int mipped,
                          int cutout, int translucent, int tripwire) {
    public static final byte DIRTY = 1, RENDERABLE = 2;
    public boolean renderable() { return (solid | mipped | cutout | translucent | tripwire) != 0; }
}
