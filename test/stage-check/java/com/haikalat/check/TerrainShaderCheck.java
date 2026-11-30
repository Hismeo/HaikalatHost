package com.haikalat.check;

import com.haikalat.host.client.TerrainMultiDraw;

import com.mojang.blaze3d.shaders.Uniform;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.system.MemoryStack;

import java.lang.reflect.Field;
import java.nio.IntBuffer;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL20C.*;

/** Exercises program replacement, relinking and temporary loss of the terrain batch inputs. */
public final class TerrainShaderCheck {
    private TerrainShaderCheck() {}

    public static void verify() {
        ShaderInstance shader = GameRenderer.getRendertypeSolidShader();
        int originalProgram = shader.getId();
        var originalBinding = binding(shader);
        require(originalBinding != null, "Stock terrain shader was not registered");
        int replacement = glCreateProgram();
        int firstVertex = 0;
        int secondVertex = 0;
        int unbatchedVertex = 0;
        try (var stack = MemoryStack.stackPush()) {
            IntBuffer attached = stack.mallocInt(glGetProgrami(originalProgram, GL_ATTACHED_SHADERS));
            glGetAttachedShaders(originalProgram, (IntBuffer) null, attached);
            String vertexSource = null;
            for (int index = 0; index < attached.limit(); index++) {
                int stage = attached.get(index);
                if (glGetShaderi(stage, GL_SHADER_TYPE) == GL_VERTEX_SHADER) {
                    vertexSource = glGetShaderSource(stage);
                } else {
                    glAttachShader(replacement, stage);
                }
            }
            require(vertexSource != null, "Stock terrain vertex shader was not attached");
            String relocated = vertexSource
                    .replace("#version 150", "#version 150\n#extension GL_ARB_explicit_uniform_location : require")
                    .replace("uniform int HaikalatTerrainBatch;", "layout(location = 200) uniform int HaikalatTerrainBatch;")
                    .replace("layout(location = 7)", "layout(location = 15)");
            firstVertex = compile(relocated);
            link(replacement, firstVertex);
            field("programId").setInt(shader, replacement);
            require(binding(shader) == null, "Shader reused bindings from a different program");
            useProgram(shader, replacement);
            checkBinding(shader, 200, 15);

            secondVertex = compile(relocated.replace("location = 200", "location = 201").replace("location = 15", "location = 14"));
            glDetachShader(replacement, firstVertex);
            link(replacement, secondVertex);
            useProgram(shader, replacement);
            checkBinding(shader, 201, 14);

            unbatchedVertex = compile(vertexSource.replace("HaikalatTerrainBatch", "AlternateTerrainBatch"));
            glDetachShader(replacement, secondVertex);
            link(replacement, unbatchedVertex);
            useProgram(shader, replacement);
            require(binding(shader) == null, "Shader retained an unavailable batch uniform");

            glDetachShader(replacement, unbatchedVertex);
            link(replacement, secondVertex);
            useProgram(shader, replacement);
            checkBinding(shader, 201, 14);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not simulate shader recompilation", failure);
        } finally {
            try {
                useProgram(shader, originalProgram);
                require(originalBinding.equals(binding(shader)), "Original terrain bindings were not restored");
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Could not restore stock terrain program", failure);
            } finally {
                glDeleteProgram(replacement);
                glDeleteShader(firstVertex);
                glDeleteShader(secondVertex);
                glDeleteShader(unbatchedVertex);
            }
        }
        LogUtils.getLogger().info("Terrain shader replacement and relink check passed");
    }

    private static int compile(String source) {
        int shader = glCreateShader(GL_VERTEX_SHADER);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String failure = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new AssertionError(failure);
        }
        return shader;
    }

    private static void link(int program, int vertex) {
        glAttachShader(program, vertex);
        glLinkProgram(program);
        require(glGetProgrami(program, GL_LINK_STATUS) != GL_FALSE, glGetProgramInfoLog(program));
    }

    private static void checkBinding(ShaderInstance shader, int uniform, int attribute) {
        var binding = binding(shader);
        require(binding != null && location(binding, "enabledUniform") == uniform && location(binding, "offsetAttribute") == attribute,
                "Stale terrain binding for program " + shader.getId() + ": " + binding);
    }

    @SuppressWarnings("unchecked")
    private static void useProgram(ShaderInstance shader, int program) throws ReflectiveOperationException {
        // Recompiling render mods replace this field and refresh the existing ShaderInstance's locations.
        field("programId").setInt(shader, program);
        ((Collection<?>) field("samplerLocations").get(shader)).clear();
        ((Collection<?>) field("uniformLocations").get(shader)).clear();
        ((Map<?, ?>) field("uniformMap").get(shader)).clear();
        for (Uniform uniform : (List<Uniform>) field("uniforms").get(shader)) {
            uniform.setLocation(-1);
        }
        var update = ShaderInstance.class.getDeclaredMethod("updateLocations");
        update.setAccessible(true);
        update.invoke(shader);
    }

    private static Field field(String name) throws ReflectiveOperationException {
        Field field = ShaderInstance.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Object binding(ShaderInstance shader) {
        try {
            var method = TerrainMultiDraw.class.getDeclaredMethod("shader", ShaderInstance.class);
            method.setAccessible(true);
            return method.invoke(null, shader);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static int location(Object binding, String name) {
        try {
            var method = binding.getClass().getDeclaredMethod(name);
            method.setAccessible(true);
            return (Integer) method.invoke(binding);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
