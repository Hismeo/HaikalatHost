package com.haikalat.host.renderer.api.asset;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import java.util.Arrays;

/** Borrowed baked quad lists. Source words are never rewritten, including during glint and outline passes. */
public final class ItemMesh {
    public enum Material { CUTOUT, TRANSLUCENT, SEPARATE_TRANSLUCENT }
    public static final class Face {
        public int[] words;
        public int tintIndex;
        public float nx,ny,nz;
        public boolean shaded;
    }
    private Face[] faces=new Face[16];
    private Template shared;
    private int size, tinted, resolved, lastTint = -1;
    private int[] colors = new int[0];
    private int uniformColor = -1;
    private boolean uniform = true;
    public final Matrix4f transform=new Matrix4f();
    /** A standard display transform keeps the original operation order after the hand pose. */
    public final Vector3f translation=new Vector3f(), rotation=new Vector3f(), scale=new Vector3f(1),
            rightRotation=new Vector3f();
    public boolean standardTransform;
    public int count,seed,texture,glint;
    public float scaleY,scaleZ,spin,bob;
    public boolean volume,spread;
    public Material material = Material.CUTOUT;

    public void reset() {
        if (shared==null) for (int i=0; i<size; i++) faces[i].words=null;
        shared=null;
        size=tinted=resolved=0;
        lastTint=uniformColor=-1;
        uniform=true;
        transform.identity();
        standardTransform=false;
        count=seed=texture=glint=0;
        scaleY=scaleZ=1;
        spin=bob=0;
        volume=spread=false;
        material=Material.CUTOUT;
    }

    public int size() { return size; }
    public Face face(int i) { return shared==null ? faces[i] : shared.faces[i]; }

    /** Transfer a baked model's immutable face list and color selectors. Actual colors,
     * transforms, foil and texture bindings stay on this stack's cursor. */
    public Template freeze() {
        if (shared!=null) return shared;
        shared=new Template(Arrays.copyOf(faces,size),tinted);
        faces=new Face[16];
        return shared;
    }

    public void borrow(Template template) {
        if (size!=0 || shared!=null) throw new IllegalStateException("Cursor already populated");
        shared=template;
        size=template.faces.length;
        tinted=template.tinted;
    }

    public boolean needsColors() { return resolved<tinted; }

    /** Sample every colored face once, in model order, even when many use the same selector. */
    public void resolve(int index, int rgba) {
        if (index<=lastTint || index>=size || face(index).tintIndex<0)
            throw new IllegalArgumentException("Unexpected tint at " + index);
        if (colors.length<size) colors=Arrays.copyOf(colors,Math.max(16,Integer.highestOneBit(size)*2));
        colors[index]=rgba;
        lastTint=index;
        if (resolved++==0) uniformColor=rgba;
        else if (uniformColor!=rgba) uniform=false;
    }

    public int color(int index) {
        if (needsColors()) throw new IllegalStateException("Missing stack colors");
        return face(index).tintIndex<0 ? -1 : colors[index];
    }

    public Geometry shape() {
        if (shared==null || !uniform || needsColors() || (tinted<size && uniformColor!=-1)) return Geometry.EMPTY;
        return shared.shape();
    }

    public int uniformColor() { return uniformColor; }

    public static final class Template {
        private final Face[] faces;
        private final int tinted;
        private Geometry shape;
        private Template(Face[] faces, int tinted) { this.faces=faces; this.tinted=tinted; }

        private Geometry shape() {
            if (shape!=null) return shape;
            if (faces.length==0) return shape=Geometry.EMPTY;
            for (Face face:faces) {
                if (!face.shaded || face.words.length!=32) return shape=Geometry.EMPTY;
                for (int i=3;i<32;i+=8) if (face.words[i]!=-1) return shape=Geometry.EMPTY;
            }
            float[] data=new float[faces.length*Geometry.STRIDE];
            int at=0;
            for (Face f:faces) {
                data[at++]=f.nx;
                data[at++]=f.ny;
                data[at++]=f.nz;
                for (int i=0;i<32;i+=8) {
                    for (int j=0;j<3;j++) data[at++]=Float.intBitsToFloat(f.words[i+j]);
                    data[at++]=Float.intBitsToFloat(f.words[i+4]);
                    data[at++]=Float.intBitsToFloat(f.words[i+5]);
                }
            }
            return shape=new Geometry(data);
        }
    }

    public void quad(int[] data,int tintIndex,float nx,float ny,float nz,boolean shaded) {
        if (shared!=null) throw new IllegalStateException("Cannot mutate a shared shape");
        if (size==faces.length) faces=Arrays.copyOf(faces,size*2);
        if (faces[size]==null) faces[size]=new Face();
        var f=faces[size++];
        f.words=data;
        if (tintIndex>=0) tinted++;
        f.tintIndex=tintIndex;
        f.nx=nx;
        f.ny=ny;
        f.nz=nz;
        f.shaded=shaded;
    }
}
