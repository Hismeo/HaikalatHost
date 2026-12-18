package com.haikalat.host.renderer.resource.material;

import com.kaleblangley.haikalat.backend.GlException;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import org.lwjgl.opengl.GL;
import static org.lwjgl.opengl.GL46C.*;
import static org.lwjgl.opengl.KHRShaderSubgroup.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;

/** A fresh catalog is installed for each resource generation. */
public final class Programs implements AutoCloseable {
    private static final String ROOT = "/assets/haikalathost/shaders/";
    private final HashMap<String,ShaderProgram> loaded = new HashMap<>();
    private final String fog = source("include/fog.glsl");
    private final String light = source("include/model_light.glsl");

    private ShaderProgram faceFilter;

    /** Select once per context, before the first dispatch. The ordinary shader also
     * handles drivers with a subgroup width other than 32 or a rejected variant. */
    public ShaderProgram faceFilter() {
        if (faceFilter!=null) return faceFilter;
        if (canBallot()) {
            try {
                faceFilter=ShaderProgram.fromComputeResource(Programs.class,ROOT+"terrain/faces.comp",
                        "#extension GL_KHR_shader_subgroup_basic : require\n"
                        +"#extension GL_KHR_shader_subgroup_ballot : require\n#define HOST_BALLOT_32 1\n");
                loaded.put("terrain/faces.comp#ballot",faceFilter);
                return faceFilter;
            } catch (GlException rejected) {
                System.getLogger(Programs.class.getName()).log(System.Logger.Level.WARNING,
                        "GPU face ballot unavailable, using shared memory",rejected);
            }
        }
        return faceFilter=compute("terrain/faces");
    }

    private static boolean canBallot() {
        if (!GL.getCapabilities().GL_KHR_shader_subgroup) return false;
        int bits=GL_SUBGROUP_FEATURE_BASIC_BIT_KHR | GL_SUBGROUP_FEATURE_BALLOT_BIT_KHR;
        return glGetInteger(GL_SUBGROUP_SIZE_KHR)==32
                && (glGetInteger(GL_SUBGROUP_SUPPORTED_STAGES_KHR)&GL_COMPUTE_SHADER_BIT)!=0
                && (glGetInteger(GL_SUBGROUP_SUPPORTED_FEATURES_KHR)&bits)==bits;
    }

    public ShaderProgram compute(String name) {
        String key = name + ".comp";
        var program = loaded.get(key);
        if (program != null) return program;
        program = ShaderProgram.fromComputeSource(source(key));
        loaded.put(key, program);
        return program;
    }

    public ShaderProgram get(String name) {
        var program = loaded.get(name);
        if (program != null) return program;
        String vertex = name.equals("entity/rigid") || name.equals("entity/rigid_mask") ? "entity/rigid.vert" :
                name.equals("particle/instance") ? "particle/instance.vert" :
                name.equals("weather/column") ? "weather/column.vert" :
                name.equals("sky/horizon") ? "sky/horizon.vert" :
                name.equals("sky/dome") || name.equals("weather/border")
                        || name.equals("entity/water_depth") ? "include/unlit.vert" :
                name.equals("sky/cloud") ? "sky/cloud.vert" :
                name.startsWith("terrain/") ? "terrain/terrain.vert" :
                name.startsWith("composite/") ? "composite/fullscreen.vert" : "include/world.vert";
        boolean tails = name.equals("terrain/compact");
        String fragment = name.equals("entity/rigid") ? "entity/model.frag" :
                name.equals("entity/rigid_mask") ? "entity/mask.frag" :
                name.equals("particle/instance") ? "particle/sprite.frag" :
                name.equals("weather/column") ? "weather/rain.frag" :
                tails ? "terrain/terrain.frag" : name + ".frag";
        String code = source(vertex).replace("#include <fog>", fog).replace("#include <model_light>", light);
        if (tails) code = code.replace("#include <positions>", source("include/positions.glsl"));
        else code = code.replace("#include <positions>", "");
        program = ShaderProgram.fromSources(code,
                source(fragment).replace("#include <fog>", fog));
        loaded.put(name, program);
        return program;
    }

    private static String source(String key) {
        try (var input = Programs.class.getResourceAsStream(ROOT + key)) {
            if (input == null) throw new IllegalStateException("Missing shader " + key);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override public void close() {
        loaded.values().forEach(ShaderProgram::close);
        loaded.clear();
        faceFilter=null;
    }
}
