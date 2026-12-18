package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.render3d.geometry.IndexedGeometryArena;
import com.kaleblangley.haikalat.rendering.geometry.IndexedGeometryStorage.DrawRange;
import org.joml.Matrix4fc;
import java.util.Arrays;
import java.util.IdentityHashMap;
import static org.lwjgl.opengl.GL46C.*;
import static com.haikalat.host.renderer.resource.mesh.RigidGeometry.INSTANCE_BYTES;

/** One immutable shape per part in the resource generation. The model-to-world transform and
 * lighting are copied while the model is borrowed. Material order is decided at batch close. */
public final class RigidMeshes implements AutoCloseable {
    private static final int MAX_VERTICES=1<<19;
    private static final int BINDING=3;
    private final IdentityHashMap<Geometry,DrawRange> shapes=new IdentityHashMap<>();
    private final IdentityHashMap<Sprite,IdentityHashMap<Geometry,DrawRange>> atlasShapes = new IdentityHashMap<>();
    private int cachedShapes;
    private final Counters stats;
    private final RigidGeometry writer=new RigidGeometry();
    private final InstanceStream batch=new InstanceStream(INSTANCE_BYTES,256);
    private IndexedGeometryArena arena;
    private int uploadedVertices, size, configuredVao;
    private DrawRange[] ranges=new DrawRange[256];

    public RigidMeshes(Counters stats) { this.stats=stats; }

    /** Pay the first storage and VAO creation cost when installing the world resources. */
    public void prepare() {
        if (arena==null) arena=new IndexedGeometryArena(RigidGeometry.LAYOUT,GL_TRIANGLES,
                4096,6144,MAX_VERTICES,MAX_VERTICES/2*3);
    }
    public int size() { return size; }
    public int commandCount() { return batch.commands(); }

    public boolean add(Geometry geometry, Matrix4fc pose,int tint,int light,boolean dark) {
        return add(geometry,null,pose,pose,tint,light,dark);
    }

    public boolean add(Geometry geometry, Sprite atlas, Matrix4fc pose, Matrix4fc basis,
                       int tint, int light, boolean dark) {
        var cache = atlas == null ? shapes : atlasShapes.get(atlas);
        if (cache == null) {
            if (cachedShapes >= 8192) return false;
            atlasShapes.put(atlas, cache = new IdentityHashMap<>());
        }
        var range=cache.get(geometry);
        if (range==null) {
            if (cache.containsKey(geometry) || cachedShapes>=8192) return false;
            range=uploadShape(geometry,atlas);
            cache.put(geometry,range);
            cachedShapes++;
            if (atlas!=null && range!=null) stats.atlasUploads++;
            if (range==null) {
                stats.modelFallbacks++;
                return false;
            }
        }
        if (size==ranges.length) {
            int capacity=Math.multiplyExact(size,2);
            ranges=Arrays.copyOf(ranges,capacity);
        }
        writer.write(batch.next(),pose,basis,tint,light,dark);
        if (basis==null) stats.unlitInstances++;
        if (atlas!=null) stats.atlasInstances++;
        ranges[size++]=range;
        stats.modelInstances++;
        stats.modelVertices+=range.indexCount()/6*4;
        return true;
    }

    private DrawRange uploadShape(Geometry geometry,Sprite atlas) {
        int vertices=geometry.data().length/Geometry.STRIDE*4;
        if (vertices>MAX_VERTICES-uploadedVertices) return null;
        var mesh=RigidGeometry.bake(geometry,atlas);
        if (mesh==null) return null;
        prepare();
        var handle=arena.upload(mesh);
        configuredVao=0; // Upload may grow the arena and replace its vertex array.
        uploadedVertices+=vertices;
        stats.modelUploads++;
        return arena.range(handle);
    }

    public void omit(int first,int count) { batch.omit(first,count); }

    public void order(int first,int count) {
        if (first<0 || count<0 || first>size-count) throw new IllegalArgumentException("Invalid model run");
        // Only fold adjacent instances of the same immutable geometry inside this
        // material run. Non-contiguous instances must keep their original base.
        for (int i=first,end=first+count;i<end;) {
            var r=ranges[i];
            int next=i+1;
            while (next<end && ranges[next]==r) next++;
            batch.add(r.indexCount(),r.firstIndex(),r.baseVertex(),i,next-i);
            i=next;
        }
    }

    public void upload(StreamBuffer stream) {
        if (size==0) return;
        int vao=arena.vertexArrayId();
        if (configuredVao!=vao) configure(vao);
        stats.modelBytes+=batch.upload(stream,vao,BINDING);
    }

    private void configure(int vao) {
        for (int i=3;i<7;i++) glVertexArrayAttribFormat(vao,i,3,GL_FLOAT,false,(i-3)*12);
        glVertexArrayAttribFormat(vao,7,4,GL_UNSIGNED_BYTE,true,48);
        glVertexArrayAttribIFormat(vao,8,4,GL_UNSIGNED_INT,52);
        glVertexArrayAttribIFormat(vao,9,2,GL_UNSIGNED_INT,68);
        for (int i=3;i<=9;i++) {
            glVertexArrayAttribBinding(vao,i,BINDING);
            glEnableVertexArrayAttrib(vao,i);
        }
        glVertexArrayBindingDivisor(vao,BINDING,1);
        configuredVao=vao;
    }

    public void record(CommandBuffer cmd,int first,int count) {
        batch.record(cmd,first,count);
        stats.modelGroups++;
    }

    public int vao() { return configuredVao; }

    public void clear() {
        if (size!=0 && arena!=null) arena.collectRetired(false);
        size=0;
        batch.clear();
    }

    @Override public void close() {
        if (arena!=null) arena.close();
        batch.close();
        shapes.clear();
        atlasShapes.clear();
    }
}
