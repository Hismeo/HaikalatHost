package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.render3d.geometry.IndexedGeometryArena;
import com.kaleblangley.haikalat.rendering.geometry.IndexedGeometryStorage.DrawRange;
import java.util.Arrays;
import static org.lwjgl.opengl.GL46C.*;
import static com.haikalat.host.renderer.resource.mesh.RigidGeometry.INSTANCE_BYTES;

/** Draw ranges and GPU storage for the CPU shape IDs of one resource generation. */
public final class RigidMeshes implements AutoCloseable {
    private static final int BINDING = 3;
    private final Counters stats;
    private GeometryBuffer source;
    private final InstanceStream batch=new InstanceStream(INSTANCE_BYTES,256);
    private IndexedGeometryArena arena;
    private int configuredVao;
    private DrawRange[] ranges=new DrawRange[256];

    public RigidMeshes(Counters stats) { this.stats=stats; }

    /** Pay the first storage and VAO creation cost when installing the world resources. */
    public void prepare() {
        if (arena==null) arena=new IndexedGeometryArena(RigidGeometry.LAYOUT,GL_TRIANGLES,
                4096,6144,RigidShapes.MAX_VERTICES,RigidShapes.MAX_VERTICES/2*3);
    }
    public int commandCount() { return batch.commands(); }

    public void using(GeometryBuffer source) {
        this.source = source;
        batch.using(source.models());
    }

    private DrawRange range(int id) {
        if (id >= ranges.length) ranges = Arrays.copyOf(ranges, Math.max(id + 1, ranges.length * 2));
        if (ranges[id] != null) return ranges[id];
        prepare();
        var shapes = source.shapes();
        var handle = arena.upload(shapes.pending(id));
        configuredVao = 0;
        shapes.uploaded(id);
        stats.modelUploads++;
        if (shapes.atlas(id)) stats.atlasUploads++;
        return ranges[id] = arena.range(handle);
    }

    public void omit(int first,int count) { batch.omit(first,count); }

    public void order(int first,int count) {
        if (first<0 || count<0 || first>batch.instances()-count) throw new IllegalArgumentException("Invalid model run");
        // Only fold adjacent instances of the same immutable geometry inside this
        // material run. Non-contiguous instances must keep their original base.
        for (int i=first,end=first+count;i<end;) {
            int id = source.shape(i);
            var r = range(id);
            int next=i+1;
            while (next<end && source.shape(next)==id) next++;
            batch.add(r.indexCount(),r.firstIndex(),r.baseVertex(),i,next-i);
            i=next;
        }
    }

    public void upload(StreamBuffer stream) {
        if (batch.commands()==0) return;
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
        if (batch.commands()!=0 && arena!=null) arena.collectRetired(false);
        batch.clear();
    }

    @Override public void close() {
        if (arena!=null) arena.close();
        batch.close();
    }
}
