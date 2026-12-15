package com.haikalat.check.performance;

import net.neoforged.fml.ModList;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;

import java.lang.reflect.Modifier;
import java.util.Properties;

/** Test only. Record the actual context and public renderer settings before starting the frame clock. */
final class RendererEvidence {
    private RendererEvidence() {}

    static void verify(Properties info) {
        if (!Boolean.getBoolean("hostperf.requireGl46") || info.containsKey("gl.core46")) return;
        int major = GL46C.glGetInteger(GL46C.GL_MAJOR_VERSION);
        int minor = GL46C.glGetInteger(GL46C.GL_MINOR_VERSION);
        int profile = GL46C.glGetInteger(GL46C.GL_CONTEXT_PROFILE_MASK);
        int flags = GL46C.glGetInteger(GL46C.GL_CONTEXT_FLAGS);
        if (!GL.getCapabilities().OpenGL46 || (profile & GL46C.GL_CONTEXT_CORE_PROFILE_BIT) == 0
                || major < 4 || major == 4 && minor < 6) {
            throw new IllegalStateException("OpenGL 4.6 core required, got " + major + "." + minor + " profile=" + profile);
        }
        info.setProperty("gl.core46", "true");
        info.setProperty("gl.flags", Integer.toString(flags));
        info.setProperty("gl.no_error", Boolean.toString((flags & GL46C.GL_CONTEXT_FLAG_NO_ERROR_BIT) != 0));
        if (Boolean.getBoolean("hostperf.noErrorContext") && (flags & GL46C.GL_CONTEXT_FLAG_NO_ERROR_BIT) == 0) {
            throw new IllegalStateException("The driver did not grant the requested no-error context");
        }
        info.setProperty("gl.debug_sync", Boolean.toString(GL46C.glIsEnabled(GL46C.GL_DEBUG_OUTPUT_SYNCHRONOUS)));
        info.setProperty("gl.debug_output", Boolean.toString(GL46C.glIsEnabled(GL46C.GL_DEBUG_OUTPUT)));
        if (Boolean.getBoolean("hostperf.expectSodium")) verifySodium(info);
        System.out.println("HOSTPERF verified GL 4.6 core: " + info.getProperty("gpu")
                + ", flags=" + flags + ", synchronous debug=" + info.getProperty("gl.debug_sync")
                + ", Sodium=" + info.getProperty("sodium.version", "absent"));
    }

    // Do not compile the Host or its probe against Sodium, modify its code, or install competing renderers.
    private static void verifySodium(Properties info) {
        String prefix = "net.caffeinemc.mods.sodium.client.";
        try {
            var mod = ModList.get().getModContainerById("sodium").orElseThrow();
            info.setProperty("sodium.version", mod.getModInfo().getVersion().toString());
            Object options = Class.forName(prefix + "SodiumClientMod").getMethod("options").invoke(null);
            for (String group : new String[]{"quality", "advanced", "performance", "debug"}) {
                Object values = options.getClass().getField(group).get(options);
                for (var field : values.getClass().getFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;
                    Object value = field.get(values);
                    info.setProperty("sodium." + group + "." + field.getName(),
                            value instanceof Enum<?> e ? e.name() : String.valueOf(value));
                }
            }
            Class<?> type = Class.forName(prefix + "render.SodiumWorldRenderer");
            Object renderer = type.getMethod("instance").invoke(null);
            int visible = (Integer) type.getMethod("getVisibleChunkCount").invoke(renderer);
            if (visible <= 0) throw new IllegalStateException("Sodium rendered no visible sections");
            info.setProperty("sodium.visible", Integer.toString(visible));
            info.setProperty("sodium.renderer", String.valueOf(type.getMethod("getDebugStrings").invoke(renderer)));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot verify the active Sodium renderer and its settings", e);
        }
    }
}
