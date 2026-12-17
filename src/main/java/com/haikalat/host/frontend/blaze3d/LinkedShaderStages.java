package com.haikalat.host.frontend.blaze3d;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.VanillaPackResources;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.system.MemoryStack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static org.lwjgl.opengl.GL20C.*;

/** Checks the program actually linked by Blaze3D, including cached or mod-replaced stages. */
public final class LinkedShaderStages {
    private static final int MAX_FILE_BYTES = 64 * 1024;
    private LinkedShaderStages() {}

    /** Texture units follow the order of active sampler locations, not the digits in their names. */
    public interface Samplers {
        int haikalatHost$unit(String name, int location);
    }

    /** Host only patches known, small 1.21.1 resources. Never buffer arbitrary pack contents. */
    public static String verifiedSource(ResourceProvider resources, String file, String sha256) throws IOException {
        try (var stream = resources.open(ResourceLocation.withDefaultNamespace(file))) {
            byte[] data = stream.readNBytes(MAX_FILE_BYTES + 1);
            if (data.length > MAX_FILE_BYTES || !HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(data)).equals(sha256)) {
                throw new IOException("Unrecognized Minecraft shader resource " + file);
            }
            return new String(data, StandardCharsets.UTF_8);
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Only stock shader definitions and stages. Reload creates a new ShaderInstance and mapping. */
    public static boolean stockSamplers(ResourceProvider resources, ResourceLocation shader) {
        if (!shader.getNamespace().equals("minecraft")) return false;
        String path = "shaders/core/" + shader.getPath();
        try {
            return stock(resources, path + ".json") && stock(resources, path + ".vsh") && stock(resources, path + ".fsh");
        } catch (RuntimeException unavailable) {
            // A non-standard provider need not serve stand-alone stage files.
            return false;
        }
    }

    private static boolean stock(ResourceProvider resources, String path) {
        var resource = resources.getResource(ResourceLocation.withDefaultNamespace(path)).orElse(null);
        return resource != null && resource.source() instanceof VanillaPackResources && resource.sourcePackId().equals("vanilla");
    }

    public static boolean matches(int program, String vertex, String fragment) {
        if (glGetProgrami(program, GL_LINK_STATUS) != GL_TRUE || glGetProgrami(program, GL_ATTACHED_SHADERS) != 2) {
            return false;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var names = stack.mallocInt(2);
            var count = stack.mallocInt(1);
            glGetAttachedShaders(program, count, names);
            if (count.get(0) != 2) return false;
            boolean matchingVertex = false;
            boolean matchingFragment = false;
            for (int i = 0; i < count.get(0); i++) {
                int shader = names.get(i);
                int type = glGetShaderi(shader, GL_SHADER_TYPE);
                if (glGetShaderi(shader, GL_SHADER_SOURCE_LENGTH) > MAX_FILE_BYTES) return false;
                String source = glGetShaderSource(shader);
                matchingVertex |= type == GL_VERTEX_SHADER && vertex.equals(source);
                matchingFragment |= type == GL_FRAGMENT_SHADER && fragment.equals(source);
            }
            return matchingVertex && matchingFragment;
        }
    }
}
