package com.haikalat.host.minecraft.blaze3d;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.RenderType;

/** Extensions can retain more than one layer consumer and interleave vertices. */
public final class LayerConsumer {
    private final SectionInput.VertexSink sink;
    private final Writer[] writers = new Writer[Layer.COUNT];
    public LayerConsumer(SectionInput.VertexSink sink) { this.sink=sink; }
    public VertexConsumer layer(RenderType type) {
        var layer = Layers.of(type);
        int index = layer.ordinal();
        if (writers[index] == null) writers[index] = new Writer(layer);
        return writers[index];
    }
    public void finish() { for (var w : writers) if (w != null) w.end(); }

    private final class Writer implements VertexConsumer {
        private final Layer layer;
        private boolean pending;
        private float x,y,z,u,v;
        private int rgba,light;
        private Writer(Layer layer) { this.layer=layer; }
        private void end() {
            if (pending) sink.vertex(layer,x,y,z,rgba,u,v,light);
            pending = false;
        }
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            end();
            pending=true;
            this.x=x; this.y=y; this.z=z; u=v=0; rgba=-1; light=0;
            return this;
        }
        @Override public VertexConsumer setColor(int r, int g, int b, int a) {
            rgba=r | g<<8 | b<<16 | a<<24;
            return this;
        }
        @Override public VertexConsumer setUv(float u, float v) { this.u=u; this.v=v; return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { light=u | v<<16; return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; } //TODO ?法线给你吃了？
    }
}
