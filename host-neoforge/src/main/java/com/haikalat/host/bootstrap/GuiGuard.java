package com.haikalat.host.bootstrap;

import org.objectweb.asm.tree.ClassNode;

import java.util.Set;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;

/**
 * Optional UI acceleration. An unrecognized operation does not disable frame ownership.<br>
 * TODO
 * @see FrameGuard
 */
public final class GuiGuard {
    private static volatile boolean text, tiles;

    private GuiGuard() {}
    public static boolean text() { return text; }
    public static boolean tiles() { return tiles; }

    static void install(ClassNode node, Set<String> other) {
        boolean graphics = !targeted(other, "client.gui.GuiGraphics");
        text = graphics && !targeted(other, "client.gui.Font") && !targeted(other, "client.gui.font.FontSet")
                && !targeted(other, "client.StringSplitter") && !targeted(other, "client.resources.language.ClientLanguage")
                && !targeted(other, "network.chat.MutableComponent") && !targeted(other, "network.chat.Style");
        tiles = graphics && !targeted(other, "client.renderer.texture.TextureAtlasSprite") && stock(node, "host$tiles");
    }

    private static boolean targeted(Set<String> other, String type) {
        String name = "net.minecraft." + type;
        return other.contains(name) || other.contains(name.replace('.', '/'));
    }

    static boolean stock(ClassNode node, String hook) {
        if (!"811e1162cc909c5ca252bcabec41268eec21fdefee2579141db3a6ba12d903da"
                .equals(fingerprint(node, "blitTiledSprite", "", hook))
                || !"a02b4f3a33aaf07d06485f1287ddaa10090cf225a2f69258a997409426056246".equals(fingerprint(node, "pose"))) return false;
        boolean uv = false, draw = false;
        for (var method : node.methods) {
            // The exact descriptors are included in both fingerprints.
            if (method.name.equals("blitSprite") && method.desc.endsWith("/TextureAtlasSprite;IIIIIIIII)V"))
                uv = "5171cd4c1e12ea6f8f5ef3e04114ea5e823c357ee430a48dc2b220c5ad24a979"
                        .equals(fingerprint(node, method.name, method.desc));
            if (method.name.equals("innerBlit") && method.desc.endsWith(";IIIIIFFFF)V"))
                draw = "cc7aead3ee37796799bf5c5bc722b16eb420bf82e5c78974c0b16acaa4a95848"
                        .equals(fingerprint(node, method.name, method.desc));
        }
        return uv && draw;
    }
}
