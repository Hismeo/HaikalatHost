package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.terrain.upload.TerrainArena;
import java.util.Arrays;

import static org.lwjgl.opengl.GL46C.*;

/** Read back the shader inputs seen by real VAOs on all three streams, including nonzero ranges. */
public final class TerrainStorageTest {
    private static final String ECHO = """
        #version 450 core
        #include <positions>
        layout(location=0) in vec4 position;
        layout(location=1) in vec4 c;
        layout(location=2) in vec2 uv;
        layout(location=3) in uvec2 lightBytes;
        layout(std430,binding=0) writeonly buffer Result { uint words[]; };
        void main() {
            vec3 p = position.xyz;
            uvec2 light = lightBytes;
            decodePosition(position, p, light);
            uint i = (uint(gl_VertexID) % 4u)*7u;
            words[i] = floatBitsToUint(p.x);
            words[i+1u] = floatBitsToUint(p.y);
            words[i+2u] = floatBitsToUint(p.z);
            words[i+3u] = packUnorm4x8(c);
            words[i+4u] = floatBitsToUint(uv.x);
            words[i+5u] = floatBitsToUint(uv.y);
            words[i+6u] = light.x | (light.y<<16u);
            gl_Position=vec4(0,0,0,1);
        }
        """;

    public static void run() {
        int program=glCreateProgram(), shader=glCreateShader(GL_VERTEX_SHADER);
        int output=glCreateBuffers(), origins=glCreateBuffers();
        Counters stats=new Counters();
        try (var arena=new TerrainArena(stats,true)) {
            try (var text = TerrainStorageTest.class.getResourceAsStream(
                    "/assets/haikalathost/shaders/include/positions.glsl")) {
                if (text == null) throw new AssertionError("Missing position decoder");
                glShaderSource(shader,ECHO.replace("#include <positions>",
                        new String(text.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8)));
            } catch (java.io.IOException e) { throw new AssertionError(e); }
            glCompileShader(shader);
            if (glGetShaderi(shader,GL_COMPILE_STATUS)==0) throw new AssertionError(glGetShaderInfoLog(shader));
            glAttachShader(program,shader);
            glLinkProgram(program);
            if (glGetProgrami(program,GL_LINK_STATUS)==0) throw new AssertionError(glGetProgramInfoLog(program));
            glUseProgram(program);
            glNamedBufferData(output,112,GL_STREAM_READ);
            glNamedBufferData(origins,12,GL_STATIC_DRAW);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,output);
            glEnable(GL_RASTERIZER_DISCARD);

            var first=withSpareCapacity(mesh(1));
            var second=mesh(9);
            var a=arena.upload(first,null,-10,0,0);
            var b=arena.upload(second,null,-10,0,0);
            arena.flush();
            if (a.positionTails!=0) throw new AssertionError("Ordinary spare capacity used as compact positions");
            int bytes=first.bytes()+second.bytes();
            if (arena.storage().vertexLive()!=bytes || stats.vertexUploads!=bytes || stats.vertexWrites!=3
                    || stats.packedQuads!=4 || stats.terrainQuads!=12)
                throw new AssertionError("Overlapping or miscounted uploads");
            for (int i=0;i<Layer.COUNT;i++) {
                verify(output,origins,a,i,raw(1,i));
                verify(output,origins,b,i,raw(9,i));
            }
            long writes=stats.indexWrites;
            if (!arena.sort(b,30,0,0) || stats.vertexWrites!=3 || stats.indexWrites!=writes+1)
                throw new AssertionError("Sorting moved vertices or missed an index upload");
            arena.retire(a);
            arena.collect();
            glFinish();
            arena.collect();
            if (arena.storage().vertexLive()!=second.bytes()) throw new AssertionError("Partial retirement");
            var c=arena.upload(first,null,-10,0,0);
            arena.flush();
            for (int i=0;i<Layer.COUNT;i++) {
                verify(output,origins,c,i,raw(1,i));
                verify(output,origins,b,i,raw(9,i));
            }
            verifySparse(arena,stats,output,origins);
            arena.retire(b);
            arena.retire(c);
            verifyCandidate(arena,stats,output,origins);
            verifyBoundary(arena,stats,output,origins);
        } finally {
            glDisable(GL_RASTERIZER_DISCARD);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,0);
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER,0,0);
            glBindVertexArray(0);
            glUseProgram(0);
            glDeleteBuffers(origins);
            glDeleteBuffers(output);
            glDeleteProgram(program);
            glDeleteShader(shader);
        }
        if (stats.fenceComplete!=stats.fenceIssued || glGetError()!=GL_NO_ERROR) throw new AssertionError("Retirement");
        System.out.println("PASS terrain vertex fetch, mixed pages, water index updates and fenced reuse");
    }

    private static void verifySparse(TerrainArena arena, Counters stats, int output, int origins) {
        var original = mesh(13);
        int solid = Layer.SOLID.ordinal(), cut = Layer.CUTOUT.ordinal();
        int[] raw = new int[28*37];
        for (int i=0;i<37;i++) System.arraycopy(raw(i,solid),0,raw,i*28,28);
        for (int v : new int[]{0,1,2,11,45,47,62,147}) {
            raw[v*7 + v%3] = Float.floatToRawIntBits((v-2)*.31f+.0175f);
            raw[v*7+6] = 0x00aa00bb;
        }
        int[] packed = CompactVertices.pack(raw,raw.length);
        if (packed == null || packed.length != 39*20) throw new AssertionError("Tail alignment");
        int[] counts = new int[Layer.COUNT];
        counts[solid] = 37;
        int bytes = original.bytes() + (packed.length-original.layers()[solid].length)*4;
        original.layers()[solid] = packed;
        var mixed = new SectionMesh(original.layers(),SectionMesh.OPEN,original.local(),original.global(),
                bytes,original.compactMask(),null,counts);
        long before = stats.packedQuads;
        var s = arena.upload(mixed,null,0,0,0);
        arena.flush();
        if (s.base[solid]==0 || s.count[solid]!=37*6 || s.base[cut]!=s.base[solid]+39*4
                || stats.packedExtraBytes!=160 || stats.packedQuads!=before+38 || s.positionTails!=(1<<solid))
            throw new AssertionError("Draw, tail and following layer overlap");
        verify(output,origins,s,solid,raw);
        verify(output,origins,s,cut,raw(13,cut));
        arena.retire(s);
    }

    private static SectionMesh split(SectionMesh stable,SectionMesh edge) {
        return new SectionMesh(edge.layers(),edge.connectivity(),edge.local(),edge.global(),
                edge.bytes()+(stable==null ? 0 : stable.bytes()),edge.compactMask(),null,null,
                new SectionMesh.Partition(stable,new int[]{0,1}));
    }

    private static void verifyCandidate(TerrainArena arena,Counters stats,int output,int origins) {
        int layer = Layer.TRANSLUCENT.ordinal();
        var current = arena.upload(split(mesh(1),SectionMesh.EMPTY),null,-20,0,0);
        arena.flush();
        var old = current.primary(layer);
        long vertices = stats.vertexUploads;
        var aborted = arena.upload(split(null,SectionMesh.EMPTY),current,50,0,0);
        arena.flush();
        verifySorted(output,origins,old,new int[]{1,1},new int[]{1,0});
        verifySorted(output,origins,aborted.primary(layer),new int[]{1,1},new int[]{0,1});
        if (vertices!=stats.vertexUploads || arena.sort(current,-20,0,0))
            throw new AssertionError("Abandoned candidate mutated the published order or copied vertices");
        arena.retire(aborted);
        arena.collect();
        glFinish();
        arena.collect();
        verifySorted(output,origins,old,new int[]{1,1},new int[]{1,0});
        arena.retire(current);
        arena.collect();
        glFinish();
        arena.collect();
    }

    private static void verifyBoundary(TerrainArena arena,Counters stats,int output,int origins) {
        var initial=arena.upload(split(mesh(1),mesh(9)),null,-20,0,0);
        arena.flush();
        if (arena.storage().vertexLive()!=mesh(1).bytes()+mesh(9).bytes())
            throw new AssertionError("Merged water reserved duplicate interior vertices on the same page");
        long before=stats.vertexUploads;
        var stable=initial.secondary(0);
        var edge=mesh(13);
        var replacement=arena.upload(split(null,edge),initial,-20,0,0);
        arena.flush();
        if (initial.secondary(0)!=replacement.secondary(0) || stats.vertexUploads-before!=edge.bytes())
            throw new AssertionError("Re-uploaded a resident interior");
        arena.retire(initial);
        arena.collect();
        glFinish();
        arena.collect();
        for (int i=0;i<Layer.COUNT;i++) {
            if (i==Layer.TRANSLUCENT.ordinal()) {
                if (replacement.secondary(i)!=null || replacement.totalIndices(i)!=24)
                    throw new AssertionError("Water was split into independent draws");
                verifySorted(output,origins,replacement,new int[]{13,13,1,1},new int[]{1,0,1,0});
                if (!arena.sort(replacement,50,0,0)) throw new AssertionError("Stale water order");
                verifySorted(output,origins,replacement,new int[]{1,1,13,13},new int[]{0,1,0,1});
            } else {
                verify(output,origins,stable,i,raw(1,i));
                verify(output,origins,replacement,i,raw(13,i));
            }
        }
        before=stats.vertexUploads;
        var empty=arena.upload(split(null,SectionMesh.EMPTY),replacement,0,0,0);
        arena.flush();
        if (empty.primary(0)!=stable || empty.secondary(0)!=null || stats.vertexUploads!=before)
            throw new AssertionError("An empty border must preserve the interior without uploading vertices");
        arena.retire(replacement);
        arena.retire(empty);
        arena.collect();
        glFinish();
        arena.collect();
        if (arena.storage().vertexLive()!=0) throw new AssertionError("Interior allocation leak");
    }

    private static void verifySorted(int output,int origins,TerrainArena.Slice s,int[] offsets,int[] quads) {
        int i=Layer.TRANSLUCENT.ordinal();
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,s.page(i).positionBuffer().id());
        glBindVertexArray(s.page(i).array(i,origins,null));
        int[] actual=new int[28];
        for (int q=0;q<offsets.length;q++) {
            glDrawElementsBaseVertex(GL_POINTS,6,GL_UNSIGNED_INT,(s.first(i)+6L*q)*4,s.base[i]);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
            glGetNamedBufferSubData(output,0,actual);
            if (!Arrays.equals(actual,0,28,raw(offsets[q],i),quads[q]*28,quads[q]*28+28))
                throw new AssertionError("Merged water index mismatch at quad "+q);
        }
    }

    private static void verify(int output,int origins,TerrainArena.Slice slice,int layer,int[] expected) {
        glBindBufferBase(GL_SHADER_STORAGE_BUFFER,1,slice.page(layer).positionBuffer().id());
        glBindVertexArray(slice.page(layer).array(layer,origins,null));
        int[] actual=new int[28];
        for (int q=0; q<expected.length/28; q++) {
            glDrawArrays(GL_POINTS,slice.base[layer]+q*4,4);
            glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT|GL_SHADER_STORAGE_BARRIER_BIT);
            glGetNamedBufferSubData(output,0,actual);
            if (!Arrays.equals(actual,0,28,expected,q*28,q*28+28))
                throw new AssertionError("Vertex mismatch on layer "+layer+" quad "+q);
        }
    }

    private static SectionMesh withSpareCapacity(SectionMesh mesh) {
        int i=Layer.CUTOUT_MIPPED.ordinal();
        var counts=new int[Layer.COUNT];
        counts[i]=mesh.quads(i);
        int[] large=java.util.Arrays.copyOf(mesh.layers()[i],8192);
        java.util.Arrays.fill(large,mesh.layers()[i].length,large.length,0xdeadbeef);
        mesh.layers()[i]=large;
        return new SectionMesh(mesh.layers(),mesh.connectivity(),mesh.local(),mesh.global(),mesh.bytes(),
                mesh.compactMask(),mesh.bounds(),counts);
    }

    private static SectionMesh mesh(int offset) {
        int[][] layers=new int[Layer.COUNT][];
        int size=0, mask=0;
        for (int i=0;i<Layer.COUNT;i++) {
            int[] data=raw(offset,i);
            if (i==Layer.SOLID.ordinal() || i==Layer.CUTOUT.ordinal()) {
                data=CompactVertices.pack(data,data.length);
                mask|=1<<i;
            }
            layers[i]=data;
            size+=data.length*4;
        }
        return new SectionMesh(layers,SectionMesh.OPEN,SectionMesh.NO_ENTITIES,SectionMesh.NO_ENTITIES,size,mask,null);
    }

    private static int[] raw(int offset,int layer) {
        int[] data=new int[layer==Layer.TRANSLUCENT.ordinal() ? 56 : 28];
        for (int p=0;p<data.length;p+=7) {
            data[p]=Float.floatToRawIntBits(offset+p*.125f);
            data[p+1]=Float.floatToRawIntBits(layer-.25f);
            data[p+2]=Float.floatToRawIntBits(16-p*.0625f);
            data[p+3]=0xa5ee8fcd*p + layer*37;
            data[p+4]=Float.floatToRawIntBits((1+p)/111f);
            data[p+5]=Float.floatToRawIntBits((1+layer)/37f);
            data[p+6]=0x00a70017 + layer + (p<<16);
        }
        return data;
    }
}
