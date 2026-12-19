package com.haikalat.host.renderer.terrain.batch;

import com.haikalat.host.renderer.resource.material.Programs;
import com.haikalat.host.renderer.resource.mesh.RigidDrawTest;
import com.haikalat.host.renderer.graph.submit.GraphicsState;
import com.kaleblangley.haikalat.backend.GpuTimer;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import org.lwjgl.opengl.GL;

import java.util.Arrays;
import java.util.Random;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL46C.*;
import static org.lwjgl.opengl.KHRShaderSubgroup.*;

/** Optional hardware test. Reads generated indices only here, never in the game. */
public final class FaceComputeTest {
    private static final int[] SIZES = {1, 31, 63, 64, 65, 100, 127, 128, 129, 256, 511, 4033, 16383};
    private static final int GAP = 3;
    private static final int ROW = 2;
    private static final int GUARD = 0x5a5a5a5a;
    private static final int[] SEQUENCE = {0,1,2,2,3,0};
    private final int total = Arrays.stream(SIZES).sum() + GAP * (SIZES.length+1);
    private final int[] commands = new int[(ROW + SIZES.length + 1) * 8];
    private final float[] positions = new float[(ROW + SIZES.length + 1) * 3];
    private final float[] vertices = new float[total * 28];
    private final int[] orientations = new int[total];
    private final int directions = 3 * total + 4 * ((total + 63)/64);
    private final int[] indices = new int[directions + 3 * (total/32) + 1];
    private final int[] buffers = new int[4];
    private long checks;

    public static void main(String[] args) {
        if (!glfwInit()) throw new AssertionError("GLFW initialization failed");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(64,64,"Haikalat GPU test",0,0);
            if (window == 0) throw new AssertionError("OpenGL 4.6 context unavailable");
            glfwMakeContextCurrent(window);
            var caps=GL.createCapabilities();
            if (caps.GL_KHR_shader_subgroup) {
                System.out.println("GPU subgroups size="+glGetInteger(GL_SUBGROUP_SIZE_KHR)
                        +" stages="+glGetInteger(GL_SUBGROUP_SUPPORTED_STAGES_KHR)
                        +" features="+glGetInteger(GL_SUBGROUP_SUPPORTED_FEATURES_KHR));
            } else System.out.println("GPU subgroups unavailable");
            try (var programs = new Programs()) {
                var faces = programs.compute("terrain/faces");
                var selected=programs.faceFilter();
                for (int width:new int[]{7,5}) {
                    new FaceComputeTest().run(faces,width,null);
                    if (selected!=faces) new FaceComputeTest().run(selected,width,faces);
                }
                if (args.length>0 && args[0].equals("models")) {
                    TableUpdateTest.run();
                    com.haikalat.host.renderer.terrain.mesh.TerrainStorageTest.run();
                    com.haikalat.host.renderer.terrain.upload.PageReplacementTest.run();
                    checkDepthBias();
                    checkFramebufferRestore();
                    RigidDrawTest.run(programs);
                    com.haikalat.host.renderer.graph.IndirectGraphTest.run();
                }
            }
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void checkFramebufferRestore() {
        int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int first = glCreateFramebuffers(), second = glCreateFramebuffers();
        try {
            var state = new GraphicsState();
            for (int source : new int[]{first, second, 0}) {
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, first);
                glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
                state.save(0, false, false);
                glBindFramebuffer(GL_FRAMEBUFFER, second);
                state.restore(0);
                if (glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) != first
                        || glGetInteger(GL_READ_FRAMEBUFFER_BINDING) != source)
                    throw new AssertionError("Lost the incoming read/draw framebuffer pair");
            }
        } finally {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
            glDeleteFramebuffers(first);
            glDeleteFramebuffers(second);
        }
        System.out.println("PASS combined and split framebuffer restoration");
    }

    private static void checkDepthBias() {
        GraphicsState state = new GraphicsState();
        for (boolean enabled : new boolean[]{false,true}) {
            if (enabled) glEnable(GL_POLYGON_OFFSET_FILL);
            glPolygonOffsetClamp(3,-5,.125f);
            for (int step=0;step<5;step++) {
                state.save(0,false,false);
                if (glIsEnabled(GL_POLYGON_OFFSET_FILL)) throw new AssertionError("Inherited depth bias");
                if (step>2) state.beginBorderOffset();
                else if (step>0) state.beginTextOffset();
                if (step>0 && (!glIsEnabled(GL_POLYGON_OFFSET_FILL)
                        || glGetFloat(GL_POLYGON_OFFSET_FACTOR)!=(step>2?-3:-1)
                        || glGetFloat(GL_POLYGON_OFFSET_UNITS)!=(step>2?-3:-10)))
                    throw new AssertionError("Incorrect depth bias " + step);
                if (step==2 || step==4) GraphicsState.endOffset();
                state.restore(0);
                if (glIsEnabled(GL_POLYGON_OFFSET_FILL)!=enabled
                        || glGetFloat(GL_POLYGON_OFFSET_FACTOR)!=3 || glGetFloat(GL_POLYGON_OFFSET_UNITS)!=-5
                        || glGetFloat(GL_POLYGON_OFFSET_CLAMP)!=.125f)
                    throw new AssertionError("Depth bias on return " + step);
            }
        }
        glDisable(GL_POLYGON_OFFSET_FILL);
        glPolygonOffset(0,0);
        var mask=org.lwjgl.BufferUtils.createByteBuffer(4);
        for (int i=0;i<2;i++) {
            glColorMaski(0,true,false,false,true);
            state.save(0,false,false);
            state.beginWaterMask();
            glGetBooleani_v(GL_COLOR_WRITEMASK,0,mask);
            if (mask.getInt(0)!=0) throw new AssertionError("Boat mask leaked color");
            if (i==0) state.endWaterMask();
            state.restore(0);
            glGetBooleani_v(GL_COLOR_WRITEMASK,0,mask);
            if (mask.get(0)==0 || mask.get(1)!=0 || mask.get(2)!=0 || mask.get(3)==0)
                throw new AssertionError("Color mask on return");
        }
        glColorMaski(0,true,true,true,true);
        System.out.println("PASS depth bias restoration on normal and aborted submissions");
    }

    private void run(ShaderProgram shader, int words, ShaderProgram reference) {
        Arrays.fill(indices,0,total*3,GUARD);
        indices[indices.length-1]=GUARD;
        glCreateBuffers(buffers);
        try {
            glUseProgram(shader.id());
            glUniform1i(shader.uniformLocation("FirstDraw"),ROW);
            glUniform1i(shader.uniformLocation("VertexWords"),words);
            glUniform1i(shader.uniformLocation("CacheStart"),total*3);
            if (shader.hasUniform("DirectionStart")) glUniform1i(shader.uniformLocation("DirectionStart"),directions);
            glNamedBufferData(buffers[3],indices,GL_DYNAMIC_DRAW);
            for (int i=0; i<4; i++) glBindBufferBase(GL_SHADER_STORAGE_BUFFER,i+1,buffers[i]);
            for (long gen : new long[]{1,2,0x100000002L,0x200000000L}) {
                populate(gen);
                glNamedBufferData(buffers[1],positions,GL_DYNAMIC_DRAW);
                if (words==7) glNamedBufferData(buffers[2],vertices,GL_DYNAMIC_DRAW);
                else glNamedBufferData(buffers[2],packedVertices(),GL_DYNAMIC_DRAW);
                verify(shader,96,-112,160,true);
                if (shader.hasUniform("DirectionStart")) verifyDirections();
                verify(shader,96,-112,160,true); // Same page ranges and masks, new indirect table
                verify(shader,0,0,0,true);
                verify(shader,-96,112,-160,true);
                verify(shader,16,16,16,false);
                verify(shader,4096,0,0,true);
                verify(shader,96,-112,160,true);
            }
            if (reference!=null) compare(reference,shader,words);
            System.out.println("PASS GPU face compaction on " + glGetString(GL_RENDERER)
                    + ", " + words*4 + " bytes, 28 dispatches, " + checks + " index values checked");
        } finally {
            glUseProgram(0);
            glDeleteBuffers(buffers);
        }
    }

    private void verifyDirections() {
        int first=GAP;
        for (int count:SIZES) {
            if (count>=64 && (indices[total*3+4*(first/64)+2]&64)!=0) {
                for (int q=0;q<count/32*32;q++) {
                    int at=directions+3*(first/32+q/32);
                    int code=0;
                    for (int plane=0;plane<3;plane++) code|=((indices[at+plane]>>>(q%32))&1)<<plane;
                    if (code!=orientations[first+q]+1) throw new AssertionError("Cached direction at "+(first+q));
                }
            }
            first+=count+GAP;
        }
    }

    // Compare on the same buffers, alternating order. Each dispatch changes its view cell.
    // This hardware diagnostic samples device time only, with no timing threshold for CI.
    private void compare(ShaderProgram shared, ShaderProgram ballot, int words) {
        var programs=new ShaderProgram[]{shared,ballot};
        var timings=new long[2][12];
        try (var timer=new GpuTimer()) {
            int sequence=0;
            for (int round=-4; round<timings[0].length; round++) {
                for (int step=0;step<2;step++) {
                    int index=(step+round)&1;
                    var shader=programs[index];
                    glUseProgram(shader.id());
                    glUniform1i(shader.uniformLocation("FirstDraw"),ROW);
                    glUniform1i(shader.uniformLocation("VertexWords"),words);
                    glUniform1i(shader.uniformLocation("CacheStart"),total*3);
                    glUniform1i(shader.uniformLocation("AllowCulling"),1);
                    int eye=shader.uniformLocation("EyeCell");
                    glFinish();
                    if (!timer.begin(sequence++)) throw new AssertionError("GPU timer busy");
                    for (int i=0;i<32;i++) {
                        int sign=(i&1)==0?-1:1;
                        glUniform3f(eye,sign*96,-sign*112,sign*160);
                        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
                        glDispatchCompute(SIZES.length,1,1);
                    }
                    timer.end();
                    glFinish();
                    long time=timer.elapsedNanos();
                    if (round>=0) timings[index][round]=time/32;
                }
            }
            for (var sample:timings) Arrays.sort(sample);
            System.out.println("GPU face dispatch "+(4*words)+"B, 12 pairs, median ns shared="
                    +((timings[0][5]+timings[0][6])/2)+" ballot="+((timings[1][5]+timings[1][6])/2));
        }
        if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error after ballot comparison");
    }

    // Exercise the decoder independently, even with deliberately non-finite input and arbitrary light bytes.
    private int[] packedVertices() {
        int tail = total*4*5;
        int[] packed = new int[tail+((total*4+4)/5)*3];
        for (int i=0,j=0; i<vertices.length; i+=7,j+=5) {
            if (j%25==0) {
                packed[j] = tail-j;
                packed[j+1] = 0xfbff0000 | (j & 0xffff);
                for (int axis=0;axis<3;axis++) packed[tail++] = Float.floatToRawIntBits(vertices[i+axis]);
                continue;
            }
            packed[j]=(Float.floatToFloat16(vertices[i])&0xffff) | Float.floatToFloat16(vertices[i+1])<<16;
            packed[j+1]=(Float.floatToFloat16(vertices[i+2])&0xffff) | ((j*3571)&0xf7ff)<<16;
        }
        return packed;
    }

    private void populate(long generation) {
        var random = new Random(generation);
        Arrays.fill(commands,GUARD);
        int first = GAP;
        for (int i=0; i<SIZES.length; i++) {
            int row = ROW+i;
            int[] command = {SIZES[i]*6,i%2,0,first*4,row,SIZES[i]*6,(int)generation,(int)(generation>>>32)};
            System.arraycopy(command,0,commands,row*8,8);
            for (int j=0;j<3;j++) positions[3*row+j] = ((row+j)%5-2)*16;
            for (int j=0;j<SIZES[i];j++) {
                int firstQuad = first+j;
                int normal = random.nextInt(6), kind = random.nextInt(12);
                orientations[firstQuad] = kind < 6 ? normal : -1;
                int axis = normal/2;
                for (int k=0;k<4;k++) {
                    int corner = normal%2==1 ? k : (4-k)%4;
                    float size = kind == 6 ? .49f : kind == 5 ? .5f : 1f;
                    int base = firstQuad*28 + k*7;
                    float plane = switch (kind) {
                        case 7 -> 17f;
                        case 8 -> k==1 ? 4f : 1f;
                        case 9 -> Float.NaN;
                        case 10 -> Float.POSITIVE_INFINITY;
                        default -> 1f;
                    };
                    vertices[base+axis] = plane;
                    vertices[base+(axis+1)%3] = (corner==1 || corner==2) ? size : 0;
                    vertices[base+(axis+2)%3] = (corner>=2 || kind==11 && corner==1) ? size : 0;
                }
            }
            first += SIZES[i]+GAP;
        }
    }

    private void verify(ShaderProgram shader,int x,int y,int z,boolean enabled) {
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
        glNamedBufferData(buffers[0],commands,GL_DYNAMIC_DRAW);
        glUniform3f(shader.uniformLocation("EyeCell"),x,y,z);
        glUniform1i(shader.uniformLocation("AllowCulling"),enabled ? 1 : 0);
        glDispatchCompute(SIZES.length,1,1);
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
        int[] after = new int[commands.length];
        glGetNamedBufferSubData(buffers[0],0,after);
        glGetNamedBufferSubData(buffers[3],0,indices);
        if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error");
        int[] expected = commands.clone();
        int[] camera = {x,y,z};
        int first = GAP;
        for (int i=0; i<SIZES.length; i++) {
            int row = ROW+i;
            float[] delta = new float[3];
            boolean ordinary = enabled;
            for (int k=0; k<3;k++) {
                delta[k] = positions[3*row+k] - camera[k];
                ordinary &= Math.abs(delta[k]) <= 1024;
            }
            int at = first*6;
            for (int g=(at-6*GAP)/2; g<at/2; g++) if (indices[g]!=GUARD) throw new AssertionError("Index range overrun");
            for (int q=0; q<SIZES[i];q++) {
                int n = orientations[first+q];
                if (ordinary && n>=0 && (n%2==1 ? delta[n/2]>16 : delta[n/2]<-16)) continue;
                for (int k : SEQUENCE) {
                    int value = indices[at/2] >>> (at%2*16) & 0xffff;
                    if (value != 4*q+k) throw new AssertionError("Row " + row + " at " + at
                            + " expected " + (4*q+k) + ", got " + value);
                    at++;
                    checks++;
                }
            }
            expected[row*8] = at-first*6;
            expected[row*8+2] = first*6;
            first += SIZES[i]+GAP;
        }
        for (int g=(total-GAP)*3;g<total*3;g++) if (indices[g]!=GUARD) throw new AssertionError("Last range overrun");
        if (indices[indices.length-1]!=GUARD) throw new AssertionError("Direction range overrun");
        int delta = Arrays.mismatch(expected,after);
        if (delta>=0) throw new AssertionError("Indirect word " + delta + " expected " + expected[delta] + ", got " + after[delta]);
    }
}
