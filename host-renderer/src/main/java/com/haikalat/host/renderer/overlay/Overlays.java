package com.haikalat.host.renderer.overlay;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.OverlayInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.model.WorldText;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;
import com.haikalat.host.renderer.terrain.TerrainWorld;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import static java.lang.Float.intBitsToFloat;

public final class Overlays implements OverlayInput.Sink, OverlayInput.SectionSink {
    private static final Face[] FACES=Face.values();
    private final WorldGraph graph;
    private final WorldText text;
    private final Vector3f axis=new Vector3f(), forward=new Vector3f();
    private final Matrix4f pose=new Matrix4f();
    private FrameInput frame;
    private Fog fog;
    private float pixels;
    private boolean paths,visibility;

    public Overlays(WorldGraph graph,WorldText text) { this.graph=graph; this.text=text; }

    public void begin(FrameInput frame,Fog fog) {
        this.frame=frame;
        this.fog=fog;
        forward.set(0,0,-1).rotate(frame.rotation());
        pixels=1f/(graph.target(Slot.MAIN).height()*Math.abs(frame.projection().m11()));
    }

    @Override public void crack(double x,double y,double z,int texture,Face face,int[] vertices) {
        graph.batch(Slot.MAIN,Style.DAMAGE,texture,Fog.NONE);
        float a=(float)(x-frame.x()),b=(float)(y-frame.y()),c=(float)(z-frame.z());
        for (int i=0; i<32; i+=8) {
            float px=intBitsToFloat(vertices[i]),py=intBitsToFloat(vertices[i+1]),pz=intBitsToFloat(vertices[i+2]);
            float u=face.x==0?px:pz, v=face.y==0?-py:pz;
            if (face==Face.WEST || face==Face.SOUTH || face==Face.DOWN) u=-u;
            graph.vertex(a+px,b+py,c+pz,-1,u,v,0);
        }
    }

    @Override public void line(double x0,double y0,double z0,double x1,double y1,double z1,int rgba,float width) {
        float ax=(float)(x0-frame.x()),ay=(float)(y0-frame.y()),az=(float)(z0-frame.z());
        float bx=(float)(x1-frame.x()),by=(float)(y1-frame.y()),bz=(float)(z1-frame.z());
        // The plane containing the eye and both endpoints has a screen-space perpendicular.
        axis.set(ax,ay,az).cross(bx,by,bz);
        if (axis.lengthSquared()<1e-12f) return;
        axis.normalize(width*pixels);
        float a=forward.dot(ax,ay,az), b=forward.dot(bx,by,bz);
        if (a<=0 && b<=0) return;
        graph.batch(Slot.MAIN,Style.LINE,0,fog);
        point(ax,ay,az,a,rgba); point(ax,ay,az,-a,rgba);
        point(bx,by,bz,-b,rgba); point(bx,by,bz,b,rgba);
    }

    private void point(float x,float y,float z,float w,int color) {
        graph.vertex(x+axis.x*w,y+axis.y*w,z+axis.z*w,color,0,0,0);
    }

    private void box(double x,double y,double z,double a,double b,double c,int color,float width) {
        for (int i=0; i<4; i++) {
            double u=(i&1)==0?x:a,v=(i&2)==0?y:b,w=(i&1)==0?z:c;
            line(x,v,w,a,v,w,color,width);
            line(u,y,(i&2)==0?z:c,u,b,(i&2)==0?z:c,color,width);
            line(u,v,z,u,v,c,color,width);
        }
    }

    @Override public void marker(int x,int y,int z,int color,GlyphRun label) {
        box(x-.02,y-.02,z-.02,x+1.02,y+1.02,z+1.02,color,3);
        if (label.size()==0) return;
        pose.translation((float)(x+.5-frame.x()),(float)(y+1.2-frame.y()),(float)(z+.5-frame.z()))
                .rotate(frame.rotation()).scale(.01f,-.01f,.01f);
        text.draw(pose,label,-label.width*.5f,0,0xf000f0,1,Fog.NONE,true);
    }

    public void debug(OverlayInput input) {
        input.debug(this);
        if (!input.chunkBorders()) return;
        int x=frame.sectionX()*16,z=frame.sectionZ()*16,bottom=frame.minSection()*16,top=frame.maxSection()*16;
        for (int i=-16; i<=32; i+=16) for (int j=-16; j<=32; j+=16)
            line(x+i,bottom,z+j,x+i,top,z+j,0x7f0000ff,1);
        for (int i=0; i<=16; i+=2) {
            int c=(i&15)==0?0xffff4040:0x9900ffff;
            for (int j=0; j<=16; j+=16) {
                line(x+i,bottom,z+j,x+i,top,z+j,c,1);
                line(x+j,bottom,z+i,x+j,top,z+i,c,1);
            }
        }
        for (int y=bottom; y<=top; y+=2) {
            int c=(y&15)==0?0xffff4040:0x9900ffff;
            float width=(y&15)==0?2:1;
            line(x,y,z,x+16,y,z,c,width); line(x+16,y,z,x+16,y,z+16,c,width);
            line(x+16,y,z+16,x,y,z+16,c,width); line(x,y,z+16,x,y,z,c,width);
        }
    }

    public void sections(TerrainWorld terrain,OverlayInput input) {
        paths=input.sectionPaths();
        visibility=input.sectionVisibility();
        if (paths || visibility) terrain.debug(this);
        frame=null;
    }

    @Override public void section(int x,int y,int z,int entrances,long connections,boolean compiled) {
        if (paths) for (var face:FACES) {
            if ((entrances&face.bit)!=0)
                line(x+8,y+8,z+8,x+8+face.x*8,y+8+face.y*8,z+8+face.z*8,0xff80ff40,2);
        }
        if (visibility) box(x,y,z,x+16,y+16,z+16,!compiled?0x880000ff:
                connections==0?0x88ff00ff:0x8800ff00,1);
    }
}
