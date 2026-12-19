package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.mesh.StreamBuffer;

/** Resolve atlas sheets only after consuming the positioned text. Preserve translucent sheet order. */
public final class GlyphPlayback {
    public interface Sink { void sheet(Style style, int key, Fog fog, int first, int length); }

    private final GlyphRun line = new GlyphRun();
    private final GlyphQuads quads = new GlyphQuads();

    public void emit(GeometryBuffer.Text text, Targets targets, StreamBuffer stream, Sink sink) {
        resolve(text.line, targets);
        int total = line.size() + (text.background != 0 && line.background != null ? 1 : 0);
        int light = text.light;
        for (int first = 0; first < total;) {
            var glyph = first < line.size() ? line.get(first).glyph : line.background;
            first = quads.collect(text.pose, line, first, text.x, text.y, text.alpha, text.background);
            int start = stream.size();
            for (int i = 0; i < quads.size(); i++) {
                var q = quads.get(i);
                var s = q.sprite;
                stream.vertex(q.a.x,q.a.y,q.a.z,q.color,s.u0(),s.v0(),light);
                stream.vertex(q.b.x,q.b.y,q.b.z,q.color,s.u0(),s.v1(),light);
                stream.vertex(q.c.x,q.c.y,q.c.z,q.color,s.u1(),s.v1(),light);
                stream.vertex(q.d.x,q.d.y,q.d.z,q.color,s.u1(),s.v0(),light);
            }
            sink.sheet(glyph.intensity() ? text.intensity : text.colored, glyph.sprite().texture(),
                    text.fog, start, stream.size() - start);
        }
    }

    GlyphRun resolve(GlyphRun input, Targets targets) {
        line.clear();
        line.width = input.width;
        line.background = input.backgroundKey != 0 ? targets.glyph(input.backgroundKey) : input.background;
        for (int i = 0; i < input.size(); i++) {
            var entry = input.get(i);
            var glyph = entry.key != 0 ? targets.glyph(entry.key) : entry.glyph;
            if (glyph != null) line.add(glyph, entry.x, entry.y, entry.rgba, entry.bold, entry.italic);
        }
        return line;
    }
}
