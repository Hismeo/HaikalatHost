package com.haikalat.host.transform.rewrite;

import com.haikalat.host.transform.match.Signature;
import com.haikalat.host.transform.report.Report;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/**
 * A proof covers every static stage subscriber of the class, including reachable private helpers.
 * Fail before editing the first instruction if even one call does not have known semantics.
 */
public final class CallbackSites {
    private static final String EVENT = "net/neoforged/neoforge/client/event/RenderLevelStageEvent";
    private static final String SUBSCRIBE = "Lnet/neoforged/bus/api/SubscribeEvent;";
    public static final String MARKER = "Lcom/haikalat/host/asm/bridge/Covered;";
    private final ClassNode type;
    private final Set<MethodNode> inspected = new HashSet<>();
    private final Set<MethodInsnNode> sites = new HashSet<>();

    public CallbackSites(ClassNode type) { this.type = type; }

    public boolean rewrite() {
        inspected.clear();
        sites.clear();
        if (!Signature.eligible(type.name) || marked() || !"java/lang/Object".equals(type.superName)
                || !type.interfaces.isEmpty()) return false;
        var subscribers=new ArrayList<MethodNode>();
        for (var method : type.methods) {
            if (method.name.equals("<clinit>") && (!inspect(method) || !sites.isEmpty())) return false;
            if (method.visibleAnnotations == null || method.visibleAnnotations.stream().noneMatch(a -> SUBSCRIBE.equals(a.desc)))
                continue;
            // The runtime proof is per subscriber class. A generic Event handler could
            // also receive this stage. Never certify a second, unexamined subscription.
            if (!method.desc.equals("(L" + EVENT + ";)V")) return false;
            subscribers.add(method);
        }
        if (subscribers.isEmpty()) return false;
        int guarded=0;
        if (subscribers.stream().allMatch(this::inspect)) {
            for (var call : sites) {
                if (call.owner.endsWith("C")) call.name += "C";
                call.owner = Signature.BRIDGE;
            }
        } else {
            // Discard every tentative call rewrite. A partial proof of a helper
            // cannot be shared with another entry point. Prove all guards afresh.
            sites.clear();
            var branches=new ArrayList<StageBranch>();
            for (var listener:subscribers) {
                var branch=StageBranch.match(listener);
                if (branch==null) return false;
                branches.add(branch);
            }
            for (var branch:branches) branch.install();
            guarded=branches.size();
        }
        if (type.visibleAnnotations == null) type.visibleAnnotations = new ArrayList<>();
        type.visibleAnnotations.add(new AnnotationNode(MARKER));
        Report.note(type.name + " covered, " + sites.size() + " GL sites, " + guarded + " guarded branches");
        return true;
    }

    private boolean marked() {
        return type.visibleAnnotations != null && type.visibleAnnotations.stream().anyMatch(a -> MARKER.equals(a.desc));
    }

    private boolean inspect(MethodNode method) {
        if ((method.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC | Opcodes.ACC_SYNCHRONIZED)) != Opcodes.ACC_STATIC
                || method.instructions.size() == 0 || !method.tryCatchBlocks.isEmpty()) return false;
        if (!inspected.add(method)) return true;
        for (var insn : method.instructions) {
            if (insn instanceof MethodInsnNode call) {
                if (Signature.match(call) != null) {
                    sites.add(call);
                } else if (call.owner.equals(type.name) && call.getOpcode() == Opcodes.INVOKESTATIC) {
                    var target = type.methods.stream().filter(m -> m.name.equals(call.name) && m.desc.equals(call.desc))
                            .findFirst().orElse(null);
                    if (target == null || !inspect(target)) return false;
                } else if (!(call.getOpcode() == Opcodes.INVOKEVIRTUAL && call.owner.equals(EVENT)
                        && call.name.equals("getStage") && call.desc.equals("()L" + EVENT + "$Stage;"))) {
                    Report.note("Unknown callback edge " + type.name + " -> " + call.owner + '.' + call.name + call.desc);
                    return false;
                }
            } else if (insn instanceof FieldInsnNode field) {
                boolean local = type.name.equals(field.owner) && type.fields.stream().anyMatch(f ->
                        (f.access & Opcodes.ACC_STATIC) != 0 && f.name.equals(field.name) && f.desc.equals(field.desc));
                boolean stage = field.getOpcode() == Opcodes.GETSTATIC && field.owner.equals(EVENT + "$Stage");
                if (!local && !stage) return false;
            } else if (insn instanceof InvokeDynamicInsnNode || insn instanceof TypeInsnNode
                    || insn instanceof MultiANewArrayInsnNode || insn instanceof LdcInsnNode ldc
                    && (ldc.cst instanceof ConstantDynamic || ldc.cst instanceof Handle || ldc.cst instanceof Type)) {
                return false;
            }
        }
        return true;
    }
}
