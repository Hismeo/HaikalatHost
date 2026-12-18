package fixture.host;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import static org.lwjgl.opengl.GL46C.*;

/** Run only inside a disposable client. A native query detects skipped and double draws. */
@Mod(value="hostfixture",dist=Dist.CLIENT)
public final class Probe {
    private int program, vao, query, sentinel;
    private int oldProgram, oldVao, oldTexture;
    private boolean oldDiscard;
    private long frames;

    public Probe() {
        NeoForge.EVENT_BUS.register(Empty.class);
        NeoForge.EVENT_BUS.register(Draw.class);
        NeoForge.EVENT_BUS.register(Unknown.class);
        NeoForge.EVENT_BUS.register(this);
    }

    private void create() {
        program=glCreateProgram();
        int shader=glCreateShader(GL_VERTEX_SHADER);
        glShaderSource(shader,"#version 460 core\nvoid main(){gl_Position=vec4(float(gl_VertexID),0,0,1);}");
        glCompileShader(shader);
        if (glGetShaderi(shader,GL_COMPILE_STATUS)==0) throw new IllegalStateException(glGetShaderInfoLog(shader));
        glAttachShader(program,shader);
        glLinkProgram(program);
        glDeleteShader(shader);
        if (glGetProgrami(program,GL_LINK_STATUS)==0) throw new IllegalStateException(glGetProgramInfoLog(program));
        vao=glCreateVertexArrays();
        query=glGenQueries();
        sentinel=glCreateTextures(GL_TEXTURE_2D);
        glTextureStorage2D(sentinel,1,GL_RGBA8,1,1);
    }

    @SubscribeEvent(priority=EventPriority.HIGH)
    public void prepare(RenderLevelStageEvent event) {
        if (event.getStage()!=RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        if (program==0) create();
        if (glGetQueryi(GL_VERTICES_SUBMITTED,GL_CURRENT_QUERY)!=0) throw new IllegalStateException("Conflicting query");
        oldProgram=glGetInteger(GL_CURRENT_PROGRAM);
        oldVao=glGetInteger(GL_VERTEX_ARRAY_BINDING);
        oldTexture=glGetInteger(GL_TEXTURE_BINDING_2D);
        oldDiscard=glIsEnabled(GL_RASTERIZER_DISCARD);
        glUseProgram(program);
        glBindVertexArray(vao);
        glEnable(GL_RASTERIZER_DISCARD);
        glBindTexture(GL_TEXTURE_2D,sentinel);
        glBeginQuery(GL_VERTICES_SUBMITTED,query);
    }

    @SubscribeEvent(priority=EventPriority.LOW)
    public void check(RenderLevelStageEvent event) {
        if (event.getStage()!=RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        glEndQuery(GL_VERTICES_SUBMITTED);
        int submitted=glGetQueryObjecti(query,GL_QUERY_RESULT);
        int texture=glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D,oldTexture);
        if (!oldDiscard) glDisable(GL_RASTERIZER_DISCARD);
        glBindVertexArray(oldVao);
        glUseProgram(oldProgram);
        frames++;
        if (texture!=0 || submitted!=3 || Draw.invoked!=frames || Unknown.reads!=frames-1 || Empty.invoked==0)
            throw new IllegalStateException("Out of order callback at frame "+frames+", submitted="+submitted);
        if (frames==1 || frames%500==0)
            System.out.println("HOSTFIXTURE verified frames="+frames+" vertices="+submitted+" readbacks="+Unknown.reads);
    }

    @SubscribeEvent
    public void release(GameShuttingDownEvent event) {
        if (program==0) return;
        glDeleteProgram(program);
        glDeleteQueries(query);
        glDeleteVertexArrays(vao);
        glDeleteTextures(sentinel);
        Unknown.release();
    }
}
