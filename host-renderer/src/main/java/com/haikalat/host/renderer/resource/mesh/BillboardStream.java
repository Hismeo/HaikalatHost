package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.core.command.CommandBuffer;

import static org.lwjgl.opengl.GL46C.*;

/** Each instance expands to an indexed quad. Particle instances store two
 * rotated unit corners. Weather stores two endpoints and a height interval. */
public final class BillboardStream implements AutoCloseable {
    private final InstanceStream batch;
    private final boolean column;
    private final int vao = glCreateVertexArrays();
    private final Counters counts;

    public BillboardStream(StreamBuffer stream,Counters counts,boolean column) {
        this.counts=counts;
        this.column=column;
        batch=new InstanceStream(column ? 48 : 64,8);
        glVertexArrayElementBuffer(vao, stream.quadElements());
        glVertexArrayAttribFormat(vao, 0, 4, GL_FLOAT, false, 0);
        if (column) {
            glVertexArrayAttribFormat(vao,1,2,GL_FLOAT,false,16);
            glVertexArrayAttribFormat(vao,2,4,GL_FLOAT,false,24);
        } else {
            glVertexArrayAttribFormat(vao,1,3,GL_FLOAT,false,16);
            glVertexArrayAttribFormat(vao,2,3,GL_FLOAT,false,28);
            glVertexArrayAttribFormat(vao,5,4,GL_FLOAT,false,48);
        }
        glVertexArrayAttribFormat(vao,3,4,GL_UNSIGNED_BYTE,true,40);
        glVertexArrayAttribIFormat(vao,4,2,GL_UNSIGNED_SHORT,44);
        for (int i=0;i<(column ? 5 : 6);i++) {
            glVertexArrayAttribBinding(vao, i, 0);
            glEnableVertexArrayAttrib(vao, i);
        }
        glVertexArrayBindingDivisor(vao, 0, 1);
    }

    public String shader() { return column ? "weather/column" : "particle/instance"; }
    public int vao() { return vao; }
    public int size() { return batch.instances(); }

    public void using(GeometryBuffer page) {
        batch.using(column ? page.columns() : page.billboards());
    }

    public int order(int first, int count) {
        int command = batch.commands();
        batch.add(6, 0, 0, first, count);
        if (column) counts.weatherInstances+=count;
        else counts.particleInstances+=count;
        return command;
    }

    public void upload(StreamBuffer stream) {
        long bytes=batch.upload(stream,vao,0);
        if (column) counts.weatherBytes+=bytes;
        else counts.particleBytes+=bytes;
    }

    public void record(CommandBuffer cmd, int command) {
        batch.record(cmd, command, 1);
        if (column) counts.weatherGroups++;
        else counts.particleGroups++;
    }

    public void clear() { batch.clear(); }

    @Override public void close() {
        glDeleteVertexArrays(vao);
        batch.close();
    }
}
