package com.haikalat.host.bootstrap;

import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import java.util.ArrayList;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;
import static org.objectweb.asm.Opcodes.*;

/** The stock NeoForge monitors return before touching GL unless their debug branch is taken. */
public final class PlatformStageGuard {
    private static final String BLOCKS = "net/neoforged/neoforge/client/BlockEntityRenderBoundsDebugRenderer";
    private static final String PARTICLES = "net/neoforged/neoforge/client/ParticleBoundsDebugRenderer";
    private static final String COVERED = "Lcom/haikalat/host/asm/bridge/Covered;";
    private static final String LISTENER = "onRenderLevelStage";

    private PlatformStageGuard() {}

    public static boolean enabled() {
        // Explicit adapter mode owns its targets and coverage independently.
        return !Boolean.getBoolean("haikalathost.asm")
                && Boolean.parseBoolean(System.getProperty("haikalathost.platformStageGuards", "true"));
    }

    public static boolean monitor(String binaryName) {
        String name = binaryName.replace('.', '/');
        return BLOCKS.equals(name) || PARTICLES.equals(name);
    }

    // 21.1.215 and 21.1.267 have identical bodies. Include initialization, which may run on first use.
    private static boolean stock(ClassNode node) {
        return switch (node.name) {
            case BLOCKS -> "a83dde82b45ed6053ce34f5ac580feada609247822a0d33508706639bc1c9769".equals(fingerprint(node, LISTENER))
                    && "de8d98e26824ddf267ff00d25426246e5269f1cd71db1d72ade0b0861c539ba3".equals(fingerprint(node, "<clinit>"));
            case PARTICLES -> "7b0ea30f9c3d3edb3c742c0461d1e27655d09dbc4042c9047e7bb8506b9b4e4d".equals(fingerprint(node, LISTENER))
                    && "2bb67d6c75b573b13904adc87feefc2ea6256e359be850fa153eb7d1819ed282".equals(fingerprint(node, "<clinit>"));
            default -> false;
        };
    }

    static boolean install(ClassNode node) {
        if (!"java/lang/Object".equals(node.superName) || !node.interfaces.isEmpty()
                || node.visibleAnnotations != null && node.visibleAnnotations.stream().anyMatch(a -> COVERED.equals(a.desc))
                || !stock(node)) return false;
        MethodNode callback = null;
        for (var method : node.methods) {
            if (method.visibleAnnotations == null || method.visibleAnnotations.stream().noneMatch(
                    a -> "Lnet/neoforged/bus/api/SubscribeEvent;".equals(a.desc))) continue;
            if ("onRegisterClientCommands".equals(method.name)
                    && "(Lnet/neoforged/neoforge/client/event/RegisterClientCommandsEvent;)V".equals(method.desc)) continue;
            if (!LISTENER.equals(method.name) || (method.access & (ACC_STATIC | ACC_SYNCHRONIZED)) != ACC_STATIC)
                return false;
            callback = method;
        }
        if (callback == null) return false;
        // The first IF_ACMPEQ is the enabled && matchingStage jump. Its target has an empty stack.
        for (var insn : callback.instructions) {
            if (!(insn instanceof JumpInsnNode jump) || jump.getOpcode() != IF_ACMPEQ) continue;
            var body = jump.label.getNext();
            while (body != null && body.getOpcode() < 0) body = body.getNext();
            if (body == null) return false;
            callback.instructions.insertBefore(body, new MethodInsnNode(INVOKESTATIC,
                    "com/haikalat/host/asm/bridge/GlDispatch", "beforeUnknown", "()V", false));
            if (node.visibleAnnotations == null) node.visibleAnnotations = new ArrayList<>();
            node.visibleAnnotations.add(new AnnotationNode(COVERED));
            return true;
        }
        return false;
    }
}
