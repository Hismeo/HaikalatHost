package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

public class Inputs implements SectionInput {
    public int captures, begin, end;
    public boolean lit = true;
    public static FrameInput frame(double x, double y, double z) {
        return new FrameInput(x,y,z,.4f,17,64,4,0,1,true,new Matrix4f(),
                new Matrix4f().ortho(-100,100,-100,100,-100,100),new Quaternionf(),2,3,true,false);
    }
    public boolean loaded(int x, int z) { return x==0 && z==0; }
    public boolean lightReady(int x,int y,int z) { return lit; }
    public void beginCapture() { begin++; }
    public Snapshot capture(int x,int y,int z) { captures++; return null; }
    public void endCapture() { end++; }

    public static class Empty implements Snapshot {
        public int flags(int i) { return Cell.AIR; }
        public int light(int i) { return 0xf000f0; }
        public float ambient(int i) { return 1; }
        public float shade(Face direction) { return 1; }
        public boolean globalEntity(int i) { return false; }
        public void quads(int i,int faces,ModelSink out) {}
        public float fluidHeight(int i,int fluidId) { return 0; }
        public Fluid fluid(int i,VertexSink out) { return null; }
        public void extras(VertexSink out) {}
    }
}
