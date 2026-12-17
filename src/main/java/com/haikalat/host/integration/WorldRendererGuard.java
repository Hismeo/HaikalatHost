package com.haikalat.host.integration;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.IdentityHashMap;

/** Compare bypassed method bodies at transformation time, never per frame. */
final class WorldRendererGuard {
    // Audited NeoForge 21.1.215 (development) and 21.1.267 (client).
    private static final String WORLD = "229d5dfbf1ea5f6a0653b3b927780c4a8d12cedaf30edaec5cc9fb66061b7d8d";
    private static final String LAYER = "f8ac319ef46a77e602cfdb4069abbbf0d39c2cc6e1b91212a8f9a0a8b0b95a38";
    private static final String COMPILE = "fac3b6d0a10d629c4b34423709600c0fe638b64fc7b996c9461f61e40dac448e";
    private static volatile boolean accepted;

    static boolean accepted() { return accepted; }

    static boolean stock(ClassNode renderer) {
        return WORLD.equals(fingerprint(renderer, "renderLevel"))
                && LAYER.equals(fingerprint(renderer, "renderSectionLayer"))
                && COMPILE.equals(fingerprint(renderer, "compileSections"));
    }

    static void verify(ClassNode renderer) {
        accepted = stock(renderer);
        if (!accepted) {
            com.mojang.logging.LogUtils.getLogger().warn(
                    "Haikalat using compatibility renderer for unrecognized world methods (world={}, layer={}, compile={})",
                    fingerprint(renderer, "renderLevel"), fingerprint(renderer, "renderSectionLayer"),
                    fingerprint(renderer, "compileSections"));
        }
    }

    static void checkInjections(ClassNode renderer) {
        if (!accepted) return;
        // MixinExtras wraps the entry after standard injections. In world mode the three
        // stock bodies must still be intact, otherwise other mods' hooks must run.
        verify(renderer);
    }

    static String fingerprint(ClassNode renderer, String name) {
        MethodNode method = null;
        for (var candidate : renderer.methods) {
            if (!candidate.name.equals(name)) continue;
            if (method != null) return "overloaded";
            method = candidate;
        }
        if (method == null) return "missing";
        // Re-emit onto a fresh constant pool. Never pass live ASM labels to a second class writer.
        var labels = new IdentityHashMap<LabelNode, LabelNode>();
        for (var insn : method.instructions) if (insn instanceof LabelNode label) labels.put(label, new LabelNode());
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, renderer.name, null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC, method.name, method.desc, null, null);
        code.visitCode();
        for (var block : method.tryCatchBlocks) {
            code.visitTryCatchBlock(labels.get(block.start).getLabel(), labels.get(block.end).getLabel(),
                    labels.get(block.handler).getLabel(), block.type);
        }
        for (var insn : method.instructions) {
            if (insn.getType() == AbstractInsnNode.LINE || insn.getType() == AbstractInsnNode.FRAME) continue;
            insn.clone(labels).accept(code);
        }
        code.visitMaxs(0, 0);
        code.visitEnd();
        writer.visitEnd();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(writer.toByteArray()));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
