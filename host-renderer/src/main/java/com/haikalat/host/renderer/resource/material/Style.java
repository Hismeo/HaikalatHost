package com.haikalat.host.renderer.resource.material;

import static org.lwjgl.opengl.GL46C.*;

/** A material selects a shader and immutable raster policy, never a game RenderType. */
public enum Style {
    WATER_MASK("entity/water_depth", true, true, true, Blend.NONE, false),
    SKY("sky/horizon", false, false, false, Blend.NONE, false),
    SKY_FADE("sky/dome", false, false, false, Blend.ALPHA_REPLACE, false),
    CELESTIAL("sky/dome", false, false, false, Blend.ADD, false),
    END("sky/dome", false, false, false, Blend.ALPHA, false),
    RAIN("weather/rain", true, false, false, Blend.ALPHA_REPLACE, true),
    RAIN_DEPTH("weather/rain", true, true, false, Blend.ALPHA_REPLACE, true),
    BORDER("weather/border", true, false, false, Blend.ADD, false),
    BORDER_DEPTH("weather/border", true, true, false, Blend.ADD, false),
    SOLID("entity/model", true, true, true, Blend.NONE, true),
    ITEM("entity/model", true, true, true, Blend.ALPHA, true),
    MODEL("entity/model", true, true, false, Blend.NONE, true),
    OFFSET_MODEL("entity/model", true, true, false, Blend.NONE, true),
    ARMOR_GLINT("entity/model", true, false, false, Blend.GLINT, false),
    TRANSPARENT("entity/model", true, true, false, Blend.ALPHA, true),
    BANNER_PATTERN("entity/model", true, false, false, Blend.ALPHA, true),
    DECAL("entity/shadow", true, false, true, Blend.ALPHA, false),
    GLINT("entity/model", true, false, false, Blend.GLINT, false),
    OUTLINE("entity/mask", false, false, false, Blend.NONE, false),
    EMISSIVE("entity/model", true, false, false, Blend.ADD, false),
    BEAM("entity/beacon", true, true, true, Blend.NONE, false),
    GLOW("entity/beacon", true, false, true, Blend.ALPHA, false),
    TEXT_BACKGROUND("entity/model", true, true, false, Blend.ALPHA, false),
    TEXT("entity/text", true, true, false, Blend.ALPHA, true),
    SIGN_TEXT("entity/text", true, true, false, Blend.ALPHA, true),
    SIGN_GLYPH("entity/model", true, true, false, Blend.ALPHA, true),
    TEXT_XRAY("entity/text", false, false, false, Blend.ALPHA, true),
    GLYPH("entity/model", true, true, false, Blend.ALPHA, true),
    GLYPH_XRAY("entity/model", false, false, false, Blend.ALPHA, true),
    PARTICLE("particle/sprite", true, true, true, Blend.NONE, true),
    SMOKE("particle/sprite", true, true, true, Blend.ALPHA_REPLACE, true),
    DAMAGE("overlay/decal", true, false, true, Blend.MULTIPLY, false),
    LINE("overlay/flat", true, false, false, Blend.ALPHA, false),
    XRAY("overlay/flat", false, false, false, Blend.ALPHA, false);

    public boolean eyeSpaceSky() { return this == SKY_FADE || this == CELESTIAL || this == END; }
    public boolean fan() { return this == SKY_FADE; }
    public boolean nearest() {
        return switch (this) {
            case SOLID, MODEL, ITEM, DECAL, OFFSET_MODEL, TRANSPARENT, BANNER_PATTERN -> true;
            default -> false;
        };
    }

    public enum Blend { NONE, ALPHA, ALPHA_REPLACE, ADD, MULTIPLY, GLINT }
    public final String shader;
    public final boolean depth, write, cull, light;
    public final Blend blend;

    Style(String shader, boolean depth, boolean write, boolean cull, Blend blend, boolean light) {
        this.shader = shader;
        this.depth = depth;
        this.write = write;
        this.cull = cull;
        this.blend = blend;
        this.light = light;
    }

    public void raster(com.kaleblangley.haikalat.core.command.CommandBuffer cmd) {
        cmd.enableDepthTest(depth).depthMask(write).depthFunc(blend == Blend.GLINT ? GL_EQUAL : GL_LEQUAL)
                .enableCullFace(cull).enableBlend(blend != Blend.NONE);
        switch (blend) {
            case NONE -> {}
            case ALPHA -> cmd.blendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            case ALPHA_REPLACE -> cmd.blendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO);
            case ADD -> cmd.blendFuncSeparate(GL_SRC_ALPHA, GL_ONE, GL_ONE, GL_ZERO);
            case MULTIPLY -> cmd.blendFuncSeparate(GL_DST_COLOR, GL_SRC_COLOR, GL_ONE, GL_ZERO);
            case GLINT -> cmd.blendFuncSeparate(GL_SRC_COLOR, GL_ONE, GL_ZERO, GL_ONE);
        }
    }
}
