package com.haikalat.host.renderer.terrain;

import com.haikalat.host.frontend.blaze3d.LinkedShaderStages;
import com.haikalat.host.integration.WorldRendererGuard;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.Uniform;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.neoforged.neoforge.client.ClientHooks;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.HashSet;
import java.util.Map;

import static com.haikalat.host.frontend.blaze3d.LinkedShaderStages.verifiedSource;
import static org.lwjgl.opengl.GL45C.*;

/** A separate program. Blaze3D keeps its original shader, uniforms, sampler bindings, and caches. */
final class TerrainShader implements AutoCloseable {
    private static final String DIRECTORY = "shaders/core/";
    private static final String LIGHT = "shaders/include/light.glsl";
    private static final String FOG = "shaders/include/fog.glsl";
    private static final String STOCK_VERTEX = "e5ff19e08740d63b03e02b0bfa2ef970f53e47ad44c4ee1c390c670b8edadfa7";
    private static final String OFFSET = "HostSectionOffset";
    static final int OFFSET_ATTRIBUTE = 4;
    private static final Map<String, String> HASHES = Map.of(
            "solid.json", "744c363515c1ae0c884122b210808cff6a80e106b0d06f5993abe14382b92b67",
            "solid.fsh", "fb2caedf67f76f7ee6b6a140209e5a10d6f3c409e5dbea39333f0ca462ec64a9",
            "cutout_mipped.json", "ec9ac088624bfc35e8fa7a2c152b073f6ebd90307d11aab035a5830a5902c43a",
            "cutout_mipped.fsh", "98c902a245be68bf517b6ed752837b19a83f6e5bcfb33f95750254e810a1395c",
            "cutout.json", "f7bd5578b2151be2ff648b6335a855f48d46b6fa1302a47734d195acb85fbe02",
            "cutout.fsh", "e2cbff6fe05ec9f845370ec53293d726f299220fae7d678431d3142ecfb63c2e",
            "translucent.json", "c5705ccb3ae60b892b126213dfda15d0e7d4c930688c2b2950cb421c134c6dcc",
            "translucent.fsh", "fb2caedf67f76f7ee6b6a140209e5a10d6f3c409e5dbea39333f0ca462ec64a9",
            LIGHT, "0fdb0d7a1bc8223cd8232af7d7df84ac33463a183c8378127669a6f295e7466b",
            FOG, "a3c0f5e59aea2eaae919792b3f5c7fba3c12fbd78317da479e0fb6a25d2d4fd1");
    private static final String[] ATTRIBUTES = {"Position", "Color", "UV0", "UV2"};
    private static final int[] ATTRIBUTE_TYPES = {GL_FLOAT_VEC3, GL_FLOAT_VEC4, GL_FLOAT_VEC2, GL_INT_VEC2};
    private static final String[] UNIFORMS = {"ModelViewMat", "ProjMat", "FogShape", "Sampler2", "Sampler0",
            "ColorModulator", "FogStart", "FogEnd", "FogColor"};
    private static final int[] TYPES = {GL_FLOAT_MAT4, GL_FLOAT_MAT4, GL_INT, GL_SAMPLER_2D, GL_SAMPLER_2D,
            GL_FLOAT_VEC4, GL_FLOAT, GL_FLOAT, GL_FLOAT_VEC4};

    private final ShaderInstance original;
    private final int program;
    private final int[] from = new int[UNIFORMS.length];
    private final int[] to = new int[UNIFORMS.length];
    private final Uniform[] applied;

    private TerrainShader(ShaderInstance original, int program) {
        this.original = original;
        this.program = program;
        validateLayout(original.getId(), true);
        require(original.CHUNK_OFFSET != null && original.CHUNK_OFFSET.getLocation() >= 0 && original.CHUNK_OFFSET.getLocation()
                == glGetUniformLocation(original.getId(), "ChunkOffset"), "Unexpected ChunkOffset location");
        require(glGetFragDataLocation(original.getId(), "fragColor") == 0, "Unexpected vanilla fragment output index");
        if (program == 0) {
            applied = null;
            return;
        }
        validateLayout(program, false);
        require(glGetFragDataLocation(program, "fragColor") == 0, "Unexpected MDI fragment output index");
        for (int i = 0; i < UNIFORMS.length; i++) {
            from[i] = glGetUniformLocation(original.getId(), UNIFORMS[i]);
            to[i] = glGetUniformLocation(program, UNIFORMS[i]);
            require(from[i] >= 0 && to[i] >= 0, "Missing uniform " + UNIFORMS[i]);
        }
        applied = linkUniforms();
    }

    /** Keep only references to the current shader's upload buffers, never a frame's values. */
    private Uniform[] linkUniforms() {
        if (!WorldRendererGuard.stockShaderApply() || !(original instanceof LinkedShaderStages.Samplers)) return null;
        var values = new Uniform[UNIFORMS.length];
        for (int i = 0; i < values.length; i++) {
            if (TYPES[i] == GL_SAMPLER_2D) continue;
            var value = original.getUniform(UNIFORMS[i]);
            if (value == null || value.getClass() != Uniform.class || value.getLocation() != from[i]) return null;
            int count = TYPES[i] == GL_FLOAT_MAT4 ? 16 : TYPES[i] == GL_FLOAT_VEC4 ? 4 : 1;
            if (value.getCount() != count || (TYPES[i] == GL_INT ? value.getIntBuffer() == null
                    : value.getFloatBuffer() == null)) return null;
            values[i] = value;
        }
        return values;
    }

    static TerrainShader create(ResourceProvider resources, TerrainLayer layer, ShaderInstance original,
                                boolean direct) throws IOException {
        String name = "rendertype_" + layer.resourceName();
        String stem = DIRECTORY + name;
        require(original.getClass() == ShaderInstance.class && name.equals(original.getName()),
                "Unexpected terrain shader " + original.getName());
        verifiedSource(resources, stem + ".json", HASHES.get(layer.resourceName() + ".json"));
        var includes = Map.of(LIGHT, verifiedSource(resources, LIGHT, HASHES.get(LIGHT)),
                FOG, verifiedSource(resources, FOG, HASHES.get(FOG)));
        String vertex = preprocess(verifiedSource(resources, stem + ".vsh", STOCK_VERTEX), includes);
        String fragment = preprocess(verifiedSource(resources, stem + ".fsh", HASHES.get(layer.resourceName() + ".fsh")), includes);
        require(LinkedShaderStages.matches(original.getId(), vertex, fragment),
                "Live terrain shader source differs from the verified resource");
        if (direct) return new TerrainShader(original, 0);
        require(vertex.contains("uniform vec3 ChunkOffset;") && vertex.contains("Position + ChunkOffset;"),
                "Unexpected section offset syntax");
        int vs = compile(GL_VERTEX_SHADER, version460(vertex)
                .replace("uniform vec3 ChunkOffset;", "in vec3 " + OFFSET + ";")
                .replace("Position + ChunkOffset;", "Position + " + OFFSET + ";"));
        int fs = 0;
        int program = 0;
        boolean published = false;
        try {
            fs = compile(GL_FRAGMENT_SHADER, version460(fragment));
            program = glCreateProgram();
            require(program != 0, "Cannot allocate terrain program");
            glAttachShader(program, vs);
            glAttachShader(program, fs);
            for (int i = 0; i < ATTRIBUTES.length; i++) glBindAttribLocation(program, i, ATTRIBUTES[i]);
            glBindAttribLocation(program, OFFSET_ATTRIBUTE, OFFSET);
            glBindFragDataLocation(program, 0, "fragColor");
            glLinkProgram(program);
            require(glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE, "Terrain shader link failed: " + glGetProgramInfoLog(program));
            TerrainShader candidate = new TerrainShader(original, program);
            glDetachShader(program, vs);
            glDetachShader(program, fs);
            published = true;
            return candidate;
        } finally {
            glDeleteShader(vs);
            if (fs != 0) glDeleteShader(fs);
            if (!published && program != 0) glDeleteProgram(program);
        }
    }

    private static void validateLayout(int id, boolean vanilla) {
        String label = vanilla ? "Vanilla terrain" : "Haikalat terrain";
        int attributeCount = glGetProgrami(id, GL_ACTIVE_ATTRIBUTES);
        int uniformCount = glGetProgrami(id, GL_ACTIVE_UNIFORMS);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var type = stack.mallocInt(1);
            var length = stack.mallocInt(1);
            int userSlots = 0;
            for (int i = 0; i < attributeCount; i++) {
                String name = glGetActiveAttrib(id, i, length, type);
                int slot = glGetAttribLocation(id, name);
                if (!vanilla && name.equals(OFFSET) && slot == OFFSET_ATTRIBUTE
                        && type.get(0) == GL_FLOAT_VEC3 && length.get(0) == 1) {
                    userSlots |= 1 << slot;
                    continue;
                }
                require(slot >= 0 && slot < ATTRIBUTES.length && name.equals(ATTRIBUTES[slot])
                                && type.get(0) == ATTRIBUTE_TYPES[slot] && length.get(0) == 1,
                        label + " unsupported attribute " + name + ", location " + slot + ", type " + type.get(0));
                userSlots |= 1 << slot;
            }
            int expectedSlots = (1 << ATTRIBUTES.length) - 1;
            if (!vanilla) expectedSlots |= 1 << OFFSET_ATTRIBUTE;
            require(userSlots == expectedSlots, label + " missing vertex attribute(s)");
            for (int i = 0; i < uniformCount; i++) {
                String name = glGetActiveUniform(id, i, length, type);
                int expected = vanilla && name.equals("ChunkOffset") ? GL_FLOAT_VEC3 : 0;
                for (int j = 0; j < UNIFORMS.length; j++) if (name.equals(UNIFORMS[j])) expected = TYPES[j];
                require(expected != 0 && expected == type.get(0) && length.get(0) == 1,
                        label + " unsupported uniform " + name + ", type " + type.get(0));
            }
            require(uniformCount == UNIFORMS.length + (vanilla ? 1 : 0), label + " missing uniform(s)");
        }
    }

    private static String preprocess(String source, Map<String, String> includes) {
        return String.join("", new GlslPreprocessor() {
            private final HashSet<ResourceLocation> imported = new HashSet<>();
            @Override
            public String applyImport(boolean relative, String name) {
                ResourceLocation location = ClientHooks.getShaderImportLocation(DIRECTORY, relative, name);
                if (!imported.add(location)) return null;
                require(location.getNamespace().equals("minecraft") && includes.containsKey(location.getPath()),
                        "Unexpected GLSL import " + location);
                return includes.get(location.getPath());
            }
        }.process(source));
    }

    private static String version460(String source) {
        require(source.startsWith("#version 150"), "Unexpected original GLSL version");
        return source.replaceFirst("#version 150", "#version 460 core");
    }

    private static int compile(int type, String source) {
        int shader = glCreateShader(type);
        require(shader != 0, "Cannot allocate terrain shader");
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_TRUE) return shader;
        String info = glGetShaderInfoLog(shader);
        glDeleteShader(shader);
        throw new IllegalStateException("Terrain shader compile failed: " + info);
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }

    int program() { return program; }
    ShaderInstance original() { return original; }

    boolean allowsFaceCulling(FaceView view, boolean justApplied) {
        if (!glIsEnabled(GL_CULL_FACE) || glGetInteger(GL_CULL_FACE_MODE) != GL_BACK
                || glGetInteger(GL_FRONT_FACE) != GL_CCW || glGetInteger(GL_CLIP_ORIGIN) != GL_LOWER_LEFT) return false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var scratch = justApplied && applied != null ? null : stack.mallocFloat(16);
            view.model.set(floats(0, scratch));
            view.projection.set(floats(1, scratch));
            return view.accepts();
        }
    }

    private FloatBuffer floats(int i, FloatBuffer scratch) {
        if (scratch == null) return applied[i].getFloatBuffer();
        scratch.limit(TYPES[i] == GL_FLOAT_MAT4 ? 16 : 4);
        glGetUniformfv(original.getId(), from[i], scratch);
        return scratch;
    }

    /** Iterator entry, foreign draws and unknown apply() implementations can include raw GL writes. */
    boolean copyUniforms(SolidFrustumCulling culling, boolean justApplied) {
        boolean local = justApplied && applied != null;
        boolean allLocal = local;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var scratch = local ? null : stack.mallocFloat(16);
            for (int i = 0; i < UNIFORMS.length; i++) {
                switch (TYPES[i]) {
                    case GL_SAMPLER_2D -> {
                        int unit = local ? ((LinkedShaderStages.Samplers) original).haikalatHost$unit(UNIFORMS[i], from[i]) : -1;
                        if (unit < 0) allLocal = false;
                        glProgramUniform1i(program, to[i], unit < 0 ? glGetUniformi(original.getId(), from[i]) : unit);
                    }
                    case GL_INT -> glProgramUniform1i(program, to[i], local
                            ? applied[i].getIntBuffer().get(0) : glGetUniformi(original.getId(), from[i]));
                    case GL_FLOAT -> glProgramUniform1f(program, to[i], local
                            ? applied[i].getFloatBuffer().get(0) : glGetUniformf(original.getId(), from[i]));
                    case GL_FLOAT_VEC4 -> glProgramUniform4fv(program, to[i], floats(i, scratch));
                    case GL_FLOAT_MAT4 -> {
                        var floats = floats(i, scratch);
                        glProgramUniformMatrix4fv(program, to[i], false, floats);
                        if (culling != null) {
                            if (i == 0) culling.modelView(floats);
                            else culling.projection(floats);
                        }
                    }
                    default -> throw new AssertionError(TYPES[i]);
                }
            }
        }
        return allLocal;
    }

    @Override public void close() { if (program != 0) glDeleteProgram(program); }
}
