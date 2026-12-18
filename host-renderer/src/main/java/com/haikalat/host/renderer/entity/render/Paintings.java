package com.haikalat.host.renderer.entity.render;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.api.input.EntityBatch.Art;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import java.util.IdentityHashMap;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

/** Geometry is constant per atlas variant. Each block-sized tile still samples
 * the light on its own side of the painting, including on the outline pass. */
public final class Paintings {
    private final IdentityHashMap<Sprite,Geometry[]> variants=new IdentityHashMap<>();
    private final Matrix4f pose=new Matrix4f();
    private final Quaternionf turn=new Quaternionf();
    private final ModelDraw draw;

    public Paintings(ModelDraw draw) { this.draw=draw; }

    public void emit(EntityBatch source,State state,Matrix4fc base) {
        Art art=state.art;
        Geometry[] tiles=variants.get(art.front);
        if (tiles==null) {
            tiles=bake(art);
            variants.put(art.front,tiles);
        }
        pose.set(base).rotate(turn.rotationY((180-state.yaw)*((float)Math.PI/180)));
        int texture=art.front.texture();
        for (int i=0;i<art.width;i++) {
            float center=i+.5f-art.width*.5f;
            int x=(int)Math.floor(art.x+center*art.stepX);
            int z=(int)Math.floor(art.z+center*art.stepZ);
            for (int j=0;j<art.height;j++) {
                int y=(int)Math.floor(art.y+(j+.5f-art.height*.5f));
                int light=source.lightAt(x,y,z);
                var tile=tiles[i*art.height+j];
                draw.material(Slot.MAIN,Style.SOLID,texture,light,-1);
                draw.geometry(tile,pose);
            }
        }
        if (state.outline!=0) {
            draw.material(Slot.OUTLINE,Style.OUTLINE,texture,0,state.outline);
            for (var tile:tiles) draw.geometry(tile,pose);
        }
    }

    static Geometry[] bake(Art art) {
        var tiles=new Geometry[Math.multiplyExact(art.width,art.height)];
        var f=art.front;
        var b=art.back;
        double width=1d/art.width,height=1d/art.height;
        for (int i=0;i<art.width;i++) {
            float u0=f.u((float)(width*(art.width-i-1))),u1=f.u((float)(width*(art.width-i)));
            for (int j=0;j<art.height;j++) {
                float v0=f.v((float)(height*(art.height-j-1))),v1=f.v((float)(height*(art.height-j)));
                Tile tile=new Tile(i-art.width*.5f,j-art.height*.5f);
                tile.face(0,0,-1, 1,0,2,3, u0,v1,u1,v0);
                tile.face(0,0, 1, 7,6,4,5, b.u1(),b.v0(),b.u0(),b.v1());
                tile.face(0,1,0, 3,2,6,7, b.u0(),b.v0(),b.u1(),b.v(.0625f));
                tile.face(0,-1,0, 5,4,0,1, b.u0(),b.v0(),b.u1(),b.v(.0625f));
                tile.face(-1,0,0, 7,5,1,3, b.u(.0625f),b.v0(),b.u0(),b.v1());
                tile.face(1,0,0, 2,0,4,6, b.u(.0625f),b.v0(),b.u0(),b.v1());
                tiles[i*art.height+j]=new Geometry(tile.words);
            }
        }
        return tiles;
    }

    private static final class Tile {
        final float x,y;
        final float[] words=new float[6*Geometry.STRIDE];
        int cursor;

        Tile(float x,float y) { this.x=x; this.y=y; }

        void face(int nx,int ny,int nz,int a,int b,int c,int d,float u0,float v0,float u1,float v1) {
            words[cursor++]=nx;
            words[cursor++]=ny;
            words[cursor++]=nz;
            vertex(a,u0,v0);
            vertex(b,nx==0 ? u1 : u0,nx==0 ? v0 : v1);
            vertex(c,u1,v1);
            vertex(d,nx==0 ? u0 : u1,nx==0 ? v1 : v0);
        }

        // Corner bits are the right, top and rear sides of a 1 x 1 x 1/16 tile.
        void vertex(int bits,float u,float v) {
            words[cursor++]=x+(bits&1);
            words[cursor++]=y+(bits>>>1&1);
            words[cursor++]=(bits&4)==0 ? -.03125f : .03125f;
            words[cursor++]=u;
            words[cursor++]=v;
        }
    }
}
