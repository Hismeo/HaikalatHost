package fixture.host;

import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import static org.lwjgl.opengl.GL46C.*;

/** Deliberately not in the translation vocabulary. Restore FBO and leave another subscriber's bindings intact. */
public final class Unknown {
    static int fbo, texture;
    static long reads;

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void stage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_WEATHER) return;
        int previous=glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        if (fbo==0) {
            fbo=glCreateFramebuffers();
            texture=glCreateTextures(GL_TEXTURE_2D);
            glTextureStorage2D(texture,1,GL_RGBA8,1,1);
            glNamedFramebufferTexture(fbo,GL_COLOR_ATTACHMENT0,texture,0);
        }
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER,fbo);
        try {
            glClearBufferfv(GL_COLOR,0,new float[]{1,0,0,1});
            int[] pixel=new int[1];
            glGetTextureImage(texture,0,GL_RGBA,GL_UNSIGNED_BYTE,pixel);
            if (pixel[0]!=0xff0000ff) throw new IllegalStateException("Fixture FBO readback differs");
            reads++;
        } finally {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER,previous);
        }
    }

    static void release() {
        glDeleteFramebuffers(fbo);
        glDeleteTextures(texture);
        fbo=texture=0;
    }
}
