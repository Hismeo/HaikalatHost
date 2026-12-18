package com.haikalat.host.renderer.api.input;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.input.Cell.Face;

public interface OverlayInput {
    interface Sink {
        void crack(double x,double y,double z,int texture,Face normal,int[] vertices);
        void line(double x0,double y0,double z0,double x1,double y1,double z1,int rgba,float width);
        void marker(int x,int y,int z,int rgba,GlyphRun text);
    }
    interface SectionSink {
        void section(int x,int y,int z,int entrances,long connections,boolean compiled);
    }

    void damage(Sink sink);
    boolean hasHighlight();
    void highlight(Sink sink);
    void debug(Sink sink);
    boolean chunkBorders();
    boolean sectionPaths();
    boolean sectionVisibility();
}
