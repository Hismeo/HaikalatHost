package com.haikalat.host.bootstrap;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class PlatformStageGuardTest {
    private static final String PARTICLES = "ParticleBoundsDebugRenderer";
    private static ClassNode monitor(String name) throws IOException {
        var node = new ClassNode();
        try (var input = PlatformStageGuardTest.class.getResourceAsStream(
                "/net/neoforged/neoforge/client/" + name + ".class")) {
            assertNotNull(input);
            new ClassReader(input).accept(node, ClassReader.EXPAND_FRAMES);
        }
        return node;
    }

    private static MethodNode method(ClassNode node, String name) {
        return node.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    }

    @Test void onlyTheTakenDebugBranchForcesGl() throws IOException {
        for (var name : List.of(PARTICLES, "BlockEntityRenderBoundsDebugRenderer")) {
            var node = monitor(name);
            assertTrue(PlatformStageGuard.install(node));
            assertFalse(PlatformStageGuard.install(node));
            var code = method(node, "onRenderLevelStage").instructions;
            var target = (AbstractInsnNode)null;
            for (var insn : code) {
                if (insn.getOpcode() == IF_ACMPEQ) {
                    target = ((JumpInsnNode)insn).label;
                    break;
                }
            }
            assertNotNull(target);
            var stop = target.getPrevious();
            while (stop.getOpcode() < 0) stop = stop.getPrevious();
            assertEquals(RETURN, stop.getOpcode());
            while (target.getOpcode() < 0) target = target.getNext();
            var entry = assertInstanceOf(MethodInsnNode.class, target);
            assertEquals(INVOKESTATIC, entry.getOpcode());
            assertEquals("com/haikalat/host/asm/bridge/GlDispatch", entry.owner);
            assertEquals("beforeUnknown", entry.name);
        }
    }

    @Test void changedCallbackInitializationOrOtherSubscriberKeepsNativeDelivery() throws IOException {
        for (var name : List.of("onRenderLevelStage", "<clinit>")) {
            var node = monitor(PARTICLES);
            method(node, name).instructions.insert(new InsnNode(NOP));
            assertFalse(PlatformStageGuard.install(node));
        }
        var node = monitor(PARTICLES);
        var extra = new MethodNode(ACC_STATIC, "anotherStage", "()V", null, null);
        extra.visibleAnnotations = method(node, "onRenderLevelStage").visibleAnnotations;
        node.methods.add(extra);
        assertFalse(PlatformStageGuard.install(node));
    }
}
