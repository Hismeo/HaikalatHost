package com.haikalat.host.asm.fallback;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL11C;

/** Preserve owner as well as arguments. No catch-and-retry around a native call. */
public final class Original {
    public static void bind(boolean core, int target, int texture) {
        if (core) GL11C.glBindTexture(target, texture);
        else GL11.glBindTexture(target, texture);
    }

    public static void arrays(boolean core, int mode, int first, int count) {
        if (core) GL11C.glDrawArrays(mode, first, count);
        else GL11.glDrawArrays(mode, first, count);
    }

    private Original() {}
}
