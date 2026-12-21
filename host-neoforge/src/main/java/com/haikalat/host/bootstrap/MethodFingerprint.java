package com.haikalat.host.bootstrap;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.IdentityHashMap;

/** Hash the instructions a Host entry would bypass, ignoring debug information and stack maps. */
final class MethodFingerprint {
    private static final String CALLBACK = "org/spongepowered/asm/mixin/injection/callback/CallbackInfo";

    private MethodFingerprint() {}

    static String fingerprint(ClassNode owner, String name) {
        return fingerprint(owner, name, "", null);
    }

    static String fingerprint(ClassNode owner, String name, String descriptor) {
        return fingerprint(owner, name, descriptor, null);
    }

    static String fingerprint(ClassNode owner, String name, String descriptor, String headHook) {
        MethodNode method = null;
        for (var candidate : owner.methods) {
            if (!candidate.name.equals(name)) continue;
            if (!descriptor.isEmpty() && !candidate.desc.equals(descriptor)) continue;
            if (method != null) return "overloaded";
            method = candidate;
        }
        if (method == null) return "missing";
        if (pendingWrapper(owner, method)) return "wrapped";
        var start = headHook == null ? method.instructions.getFirst() : afterHook(owner.name, method, headHook);
        return start == null ? "modified" : hash(owner.name, method, start, null);
    }

    // MixinExtras installs whole-method wrappers after postApply. The merged handler can already
    // be present even when the original instructions have not changed yet.
    private static boolean pendingWrapper(ClassNode owner, MethodNode method) {
        for (var handler : owner.methods) {
            if (!handler.name.startsWith("wrapMethod$") || !handler.desc.contains("/Operation;")) continue;
            if (method.name.equals("renderLevel") && owner.name.endsWith("/LevelRenderer")
                    && handler.name.endsWith("host$view")) continue;
            if (canWrap(method, handler)) return true;
        }
        return false;
    }

    // A handler can coerce reference arguments or add shared state after the Operation.
    private static boolean canWrap(MethodNode method, MethodNode handler) {
        Type[] expected = Type.getArgumentTypes(method.desc);
        Type[] actual = Type.getArgumentTypes(handler.desc);
        if (actual.length <= expected.length || !actual[expected.length].getDescriptor().endsWith("/Operation;")) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if (expected[i].equals(actual[i])) continue;
            if (expected[i].getSort() != Type.OBJECT || actual[i].getSort() != Type.OBJECT) return false;
        }
        return true;
    }

    // Skip only our single cancellable HEAD hook. All code after its early return is hashed.
    private static AbstractInsnNode afterHook(String owner, MethodNode method, String hook) {
        if (!method.tryCatchBlocks.isEmpty()) return null;
        int hooks = 0;
        int checks = 0;
        for (var insn : method.instructions) {
            int op = insn.getOpcode();
            if (op == Opcodes.RETURN) return hooks == 1 && checks == 1 ? insn.getNext() : null;
            if (insn instanceof MethodInsnNode call) {
                if (call.owner.equals(owner) && call.name.endsWith(hook)) hooks++;
                else if (!call.owner.equals(CALLBACK)) return null;
                else if (call.name.equals("isCancelled")) checks++;
                else if (!call.name.equals("<init>")) return null;
            } else if (op >= 0 && op != Opcodes.NEW && op != Opcodes.DUP && op != Opcodes.LDC
                    && op != Opcodes.ICONST_1 && op != Opcodes.ASTORE && op != Opcodes.ALOAD
                    && op != Opcodes.ILOAD && op != Opcodes.IFEQ) {
                return null;
            }
        }
        return null;
    }

    static String hash(String owner, MethodNode method, AbstractInsnNode start, java.util.Set<AbstractInsnNode> omitted) {
        // Use a fresh constant pool and cloned labels. ASM's live labels belong to the transformer.
        var labels = new IdentityHashMap<LabelNode, LabelNode>();
        for (var insn : method.instructions) {
            if (insn instanceof LabelNode label) labels.put(label, new LabelNode());
        }
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, owner, null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC, method.name, method.desc, null, null);
        code.visitCode();
        for (var block : method.tryCatchBlocks) {
            code.visitTryCatchBlock(labels.get(block.start).getLabel(), labels.get(block.end).getLabel(),
                    labels.get(block.handler).getLabel(), block.type);
        }
        for (var insn = start; insn != null; insn = insn.getNext()) {
            if (omitted!=null && omitted.contains(insn)) continue;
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
