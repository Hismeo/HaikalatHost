package com.haikalat.host.bootstrap;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.IdentityHashMap;

/** Compare bypassed method bodies at transformation time, never per frame. */
public final class WorldRendererGuard {
    // Fingerprints of the 1.21.1 NeoForge 21.1.215 and 21.1.267 world bodies audited in remake.
    private static final String WORLD = "229d5dfbf1ea5f6a0653b3b927780c4a8d12cedaf30edaec5cc9fb66061b7d8d";
    private static final String LAYER = "f8ac319ef46a77e602cfdb4069abbbf0d39c2cc6e1b91212a8f9a0a8b0b95a38";
    private static final String COMPILE = "fac3b6d0a10d629c4b34423709600c0fe638b64fc7b996c9461f61e40dac448e";

    private static final String NEIGHBORS = "c921995e5531a08af316fd2d9843f3446c02fea98d318cf5964d629e93d52804";
    private static final String DIRTY = "ee9afa2d46375ef8341e9a11752448613d08080c0e1cae95a51aa1a12b32b469";
    private static final String MARK = "d5b9b82001f9dd846d6e277e4cb24ad7f4c657c3182bd5070f33b51d999be39f";
    private static volatile boolean accepted, bulkLighting;
    public static boolean accepted() { return accepted; }
    public static boolean bulkLighting() { return bulkLighting; }

    private WorldRendererGuard() {}

    static boolean stock(ClassNode renderer) {
        return WORLD.equals(fingerprint(renderer, "renderLevel"))
                && LAYER.equals(fingerprint(renderer, "renderSectionLayer"))
                && COMPILE.equals(fingerprint(renderer, "compileSections"));
    }

    static void verify(ClassNode renderer) {
        // This optimization bypasses the two point notifications, including their
        // hooks. A change here should disable only the range optimization.
        bulkLighting = NEIGHBORS.equals(fingerprint(renderer, "setSectionDirtyWithNeighbors", "(III)V"))
                && DIRTY.equals(fingerprint(renderer, "setSectionDirty", "(III)V"))
                && MARK.equals(fingerprint(renderer, "setSectionDirty", "(IIIZ)V"));
        checkWorld(renderer);
    }

    private static void checkWorld(ClassNode renderer) {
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
        checkWorld(renderer);
        bulkLighting &= DIRTY.equals(fingerprint(renderer, "setSectionDirty", "(III)V"))
                && NEIGHBORS.equals(fingerprint(renderer,"setSectionDirtyWithNeighbors","(III)V","host$light"))
                && MARK.equals(fingerprint(renderer,"setSectionDirty","(IIIZ)V","host$dirty"));
    }

    /** A single cancellable HEAD injection precedes the original body. Only strip
     * our hook plus its callback plumbing. All original instructions after the
     * early return are checked again, including any later mixin or redirect. */
    private static AbstractInsnNode original(String owner,MethodNode method,String hook) {
        if (!method.tryCatchBlocks.isEmpty()) return null;
        int hooks=0,checks=0;
        for (var insn:method.instructions) {
            int op=insn.getOpcode();
            if (op==Opcodes.RETURN) return hooks==1 && checks==1 ? insn.getNext() : null;
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(owner) && call.name.endsWith(hook)) hooks++;
                else if (!call.owner.equals("org/spongepowered/asm/mixin/injection/callback/CallbackInfo")) return null;
                else if (call.name.equals("isCancelled")) checks++;
                else if (!call.name.equals("<init>")) return null;
            } else if (op>=0 && op!=Opcodes.NEW && op!=Opcodes.DUP && op!=Opcodes.LDC && op!=Opcodes.ICONST_1
                    && op!=Opcodes.ASTORE && op!=Opcodes.ALOAD && op!=Opcodes.ILOAD && op!=Opcodes.IFEQ) return null;
        }
        return null;
    }

    static String fingerprint(ClassNode renderer, String name) {
        return fingerprint(renderer, name, "");
    }

    private static String fingerprint(ClassNode renderer, String name, String descriptor) {
        return fingerprint(renderer,name,descriptor,null);
    }

    private static String fingerprint(ClassNode renderer, String name, String descriptor, String hook) {
        MethodNode method = null;
        for (var candidate : renderer.methods) {
            if (!candidate.name.equals(name) || !descriptor.isEmpty() && !candidate.desc.equals(descriptor)) continue;
            if (method != null) return "overloaded";
            method = candidate;
        }
        if (method == null) return "missing";
        var start=hook==null ? method.instructions.getFirst() : original(renderer.name,method,hook);
        if (start==null) return "modified";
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
        for (var insn=start;insn!=null;insn=insn.getNext()) {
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
