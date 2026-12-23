package com.haikalat.host.minecraft.blaze3d;

import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.model.GlyphKeys;
import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import static org.lwjgl.opengl.GL46C.*;

/** Leases are keyed by owner, generation, extent and both physical attachments. */
public final class NativeTargets implements Targets {
    private final Minecraft game;

    //TODO 为什么fbo这存这些东西 fku
    private final TextureKeys textures;
    private final GlyphKeys glyphs = new GlyphKeys();
    private int lightmap;

    private final LevelRenderer renderer;
    private final RenderTarget[] owners=new RenderTarget[Slot.values().length];
    private final Target[] leases=new Target[owners.length]; //TODO RenderTarget → Target → PresentationTarget??? 翻译大王 这项目能跑也是牛逼
    private long version;

    public NativeTargets(Minecraft game, LevelRenderer renderer, TextureKeys textures) {
        this.game = game;
        this.renderer = renderer;
        this.textures = textures;
    }

    @Override public int texture(int key) {
        if (key == 0) return 0;
        if (key == TextureKeys.LIGHTMAP) return lightmap;
        return game.getTextureManager().getTexture(textures.location(key)).getId();
    }

    public void lightmap(int texture) { lightmap = texture; }
    public GlyphKeys glyphs() { return glyphs; }
    @Override public GlyphRun.Glyph glyph(int key) { return GlyphAtlas.resolve(glyphs.binding(key), textures); }

    private RenderTarget owner(Slot slot) {
        return switch(slot) {
            case MAIN -> game.getMainRenderTarget();
            case OUTLINE -> renderer.entityTarget();
            case ITEMS -> renderer.getItemEntityTarget();
            case TRANSLUCENT -> renderer.getTranslucentTarget();
            case CLOUDS -> renderer.getCloudsTarget();
            case PARTICLES -> renderer.getParticlesTarget();
            case WEATHER -> renderer.getWeatherTarget();
        };
    }

    @Override public Target find(Slot slot) {
        int i=slot.ordinal();
        var current=owner(slot);
        if (current==null) {
            owners[i]=null;
            return leases[i]=null;
        }
        Target t=leases[i];
        if (owners[i]!=current || t==null || t.framebuffer()!=current.frameBufferId || t.width()!=current.width
                || t.height()!=current.height || t.color()!=current.getColorTextureId() || t.depth()!=current.getDepthTextureId()) {
            owners[i]=current;
            t=leases[i]=new Target(current.frameBufferId,current.getColorTextureId(),current.getDepthTextureId(),
                    current.width,current.height,++version);
        }
        return t;
    }

    public void bind(Slot slot) {
        RenderTarget t=owner(slot);
        if (t==null) throw new IllegalStateException("Missing "+slot);
        t.bindWrite(false);
    }

    /** Vanilla bindWrite(false) binds both sides without updating the viewport. Keep
     * custom targets' bind hooks, and never assume an external draw kept the read FBO. */
    public void restoreMain() {
        var main = game.getMainRenderTarget();
        if (main.getClass() == MainTarget.class && glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == main.frameBufferId
                && glGetInteger(GL_READ_FRAMEBUFFER_BINDING) == main.frameBufferId) return;
        main.bindWrite(false);
    }

    public void verify(Slot slot) {
        Target t=find(slot);
        if (t==null && slot!=Slot.MAIN) { bind(Slot.MAIN); return; }
        if (t==null || !t.valid()) throw new IllegalStateException("Invalid "+slot+" after callback");
        int fbo=t.framebuffer();
        if (glGetNamedFramebufferAttachmentParameteri(fbo,GL_COLOR_ATTACHMENT0,GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME)!=t.color()
                || t.depth()>0 && glGetNamedFramebufferAttachmentParameteri(fbo,GL_DEPTH_ATTACHMENT,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME)!=t.depth()) {
            throw new IllegalStateException("Callback detached a live "+slot+" attachment");
        }
        if (glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING)!=fbo) bind(slot);
    }

    //TODO 依旧想到什么加什么
    @Override public boolean separateTransparency() { return ((HostLevel)renderer).host$separate(); }
    @Override public boolean outlines() { return renderer.shouldShowEntityOutlines(); }
}
