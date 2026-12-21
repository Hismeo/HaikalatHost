package com.haikalat.host.bootstrap;

import com.mojang.logging.LogUtils;
import org.objectweb.asm.tree.ClassNode;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;

/** Verify the world entry and the independent bulk lighting optimization at transform time. */
public final class WorldRendererGuard {
    // Fingerprints of the 1.21.1 NeoForge 21.1.215 and 21.1.267 world bodies audited in remake.
    private static final String WORLD = "229d5dfbf1ea5f6a0653b3b927780c4a8d12cedaf30edaec5cc9fb66061b7d8d";
    private static final String LAYER = "f8ac319ef46a77e602cfdb4069abbbf0d39c2cc6e1b91212a8f9a0a8b0b95a38";
    private static final String COMPILE = "fac3b6d0a10d629c4b34423709600c0fe638b64fc7b996c9461f61e40dac448e";

    private static final String NEIGHBORS = "c921995e5531a08af316fd2d9843f3446c02fea98d318cf5964d629e93d52804";
    private static final String DIRTY = "ee9afa2d46375ef8341e9a11752448613d08080c0e1cae95a51aa1a12b32b469";
    private static final String MARK = "d5b9b82001f9dd846d6e277e4cb24ad7f4c657c3182bd5070f33b51d999be39f";

    private static volatile boolean accepted;
    private static volatile boolean bulkLighting;
    private static boolean gecko;

    private WorldRendererGuard() {}

    public static boolean accepted() { return accepted; }
    public static boolean bulkLighting() { return bulkLighting; }

    static void verify(ClassNode renderer, boolean geckoWorld) {
        gecko = geckoWorld;
        bulkLighting = stockLighting(renderer, null, null);
        checkWorld(renderer,false);
    }

    static void checkInjections(ClassNode renderer) {
        if (!accepted) return;
        checkWorld(renderer,true);
        bulkLighting &= stockLighting(renderer, "host$light", "host$dirty");
    }

    // A changed notification disables range updates without giving up the entire world.
    private static boolean stockLighting(ClassNode renderer, String lightHook, String dirtyHook) {
        return NEIGHBORS.equals(fingerprint(renderer, "setSectionDirtyWithNeighbors", "(III)V", lightHook))
                && DIRTY.equals(fingerprint(renderer, "setSectionDirty", "(III)V"))
                && MARK.equals(fingerprint(renderer, "setSectionDirty", "(IIIZ)V", dirtyHook));
    }

    private static void checkWorld(ClassNode renderer, boolean install) {
        String world = fingerprint(renderer, "renderLevel");
        String layer = fingerprint(renderer, "renderSectionLayer");
        String compile = fingerprint(renderer, "compileSections");
        accepted = LAYER.equals(layer) && COMPILE.equals(compile) &&
                (WORLD.equals(world) || gecko && world.length()==64 && GeckoWorldHooks.verify(renderer,WORLD,install));
        if (!accepted) {
            LogUtils.getLogger().warn(
                    "Haikalat using compatibility renderer for unrecognized world methods (world={}, layer={}, compile={})",
                    world, layer, compile);
        }
    }
}
