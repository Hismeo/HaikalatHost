package com.haikalat.host.transform.rewrite;

import com.haikalat.host.transform.match.Signature;
import com.haikalat.host.transform.report.Report;
import java.util.ArrayList;
import java.util.Map;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Two explicitly selected platform subscribers have a side-effect-free early return.
 * Prove the entry sequence only. The entire drawing branch remains physical, including
 * helpers, callbacks, and buffer access. No assumption about the debug flag at runtime.
 */
public final class DebugGuard {
    private static final String EVENT = "net/neoforged/neoforge/client/event/RenderLevelStageEvent";
    private static final String STAGE = EVENT + "$Stage";
    private static final String SUBSCRIBE = "Lnet/neoforged/bus/api/SubscribeEvent;";
    private static final Map<String,String> LISTENERS = Map.of(
            "net.neoforged.neoforge.client.BlockEntityRenderBoundsDebugRenderer", "AFTER_BLOCK_ENTITIES",
            "net.neoforged.neoforge.client.ParticleBoundsDebugRenderer", "AFTER_PARTICLES");

    public static boolean supported(String binaryName) { return LISTENERS.containsKey(binaryName); }

    public static boolean rewrite(ClassNode type) {
        String stage = LISTENERS.get(type.name.replace('/', '.'));
        if (stage == null || !"java/lang/Object".equals(type.superName) || !type.interfaces.isEmpty()) return false;
        if (type.visibleAnnotations != null && type.visibleAnnotations.stream().anyMatch(a -> CallbackSites.MARKER.equals(a.desc)))
            return false;
        if (type.fields.stream().noneMatch(f -> f.name.equals("enabled") && f.desc.equals("Z")
                && (f.access & ACC_STATIC) != 0)) return false;

        MethodNode listener = null;
        for (var method : type.methods) {
            if (method.name.equals("<clinit>") && !initializesFlagOnly(type, method)) return false;
            if (method.visibleAnnotations == null || method.visibleAnnotations.stream().noneMatch(a -> SUBSCRIBE.equals(a.desc))) continue;
            if (method.name.equals("onRegisterClientCommands")
                    && method.desc.equals("(Lnet/neoforged/neoforge/client/event/RegisterClientCommandsEvent;)V")) continue;
            if (listener != null || !method.name.equals("onRenderLevelStage") || !method.desc.equals("(L" + EVENT + ";)V")
                    || (method.access & (ACC_STATIC | ACC_NATIVE | ACC_ABSTRACT | ACC_SYNCHRONIZED)) != ACC_STATIC
                    || !method.tryCatchBlocks.isEmpty()) return false;
            listener = method;
        }
        if (listener == null) return false;
        AbstractInsnNode entry = physicalBranch(type, listener, stage);
        if (entry == null) return false;
        listener.instructions.insertBefore(entry, new MethodInsnNode(INVOKESTATIC, Signature.BRIDGE,
                "beforeUnknown", "()V", false));
        if (type.visibleAnnotations == null) type.visibleAnnotations = new ArrayList<>();
        type.visibleAnnotations.add(new AnnotationNode(CallbackSites.MARKER));
        Report.note(type.name + " guarded, physical on active " + stage);
        return true;
    }

    private static boolean initializesFlagOnly(ClassNode type, MethodNode m) {
        var first = instruction(m.instructions.getFirst());
        if (first == null || first.getOpcode() != ICONST_0 || !m.tryCatchBlocks.isEmpty()) return false;
        var store = instruction(first.getNext());
        if (!flag(type, store, PUTSTATIC)) return false;
        var end = instruction(store.getNext());
        return end != null && end.getOpcode() == RETURN && instruction(end.getNext()) == null;
    }

    private static AbstractInsnNode physicalBranch(ClassNode owner, MethodNode m, String stage) {
        AbstractInsnNode flag = instruction(m.instructions.getFirst());
        if (!flag(owner, flag, GETSTATIC)) return null;
        if (!(instruction(flag.getNext()) instanceof JumpInsnNode disabled) || disabled.getOpcode() != IFEQ) return null;
        if (!(instruction(disabled.getNext()) instanceof VarInsnNode arg) || arg.getOpcode() != ALOAD || arg.var != 0) return null;
        if (!(instruction(arg.getNext()) instanceof MethodInsnNode get) || get.getOpcode() != INVOKEVIRTUAL
                || get.itf || !get.owner.equals(EVENT) || !get.name.equals("getStage") || !get.desc.equals("()L"+STAGE+";")) return null;
        if (!(instruction(get.getNext()) instanceof FieldInsnNode expected) || expected.getOpcode() != GETSTATIC
                || !expected.owner.equals(STAGE) || !expected.name.equals(stage) || !expected.desc.equals("L"+STAGE+";")) return null;
        if (!(instruction(expected.getNext()) instanceof JumpInsnNode active) || active.getOpcode() != IF_ACMPEQ) return null;
        var stop = instruction(active.getNext());
        if (stop == null || stop.getOpcode() != RETURN || instruction(disabled.label) != stop) return null;
        var body = instruction(stop.getNext());
        return instruction(active.label) == body ? body : null;
    }

    private static boolean flag(ClassNode owner, AbstractInsnNode node, int opcode) {
        return node instanceof FieldInsnNode f && f.getOpcode() == opcode && f.owner.equals(owner.name)
                && f.name.equals("enabled") && f.desc.equals("Z");
    }

    private static AbstractInsnNode instruction(AbstractInsnNode node) {
        while (node != null && node.getOpcode() < 0) node = node.getNext();
        return node;
    }

    private DebugGuard() {}
}
