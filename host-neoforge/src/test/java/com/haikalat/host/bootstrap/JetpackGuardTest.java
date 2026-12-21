package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class JetpackGuardTest {
    @Test void anyChangedSizingOrAdditionalDrawOnTheParentChainDisablesTheRoute() throws IOException {
        for (String parent : new String[]{"FlameParticle","RisingParticle","SmokeParticle","BaseAshSmokeParticle"}) {
            var node = new ClassNode();
            try (var in = getClass().getResourceAsStream("/net/minecraft/client/particle/" + parent + ".class")) {
                new ClassReader(in).accept(node, 0);
            }
            assertNotEquals(0, JetpackGuard.proof(node, Set.of()));
            assertEquals(0, JetpackGuard.proof(node, Set.of(node.name)));
            assertEquals(0, JetpackGuard.proof(node, Set.of(node.name.replace('/', '.'))));
            var sizing = node.methods.stream().filter(m -> m.name.equals("getQuadSize")).findFirst();
            if (sizing.isPresent()) sizing.get().instructions.insert(new InsnNode(Opcodes.NOP));
            else node.methods.add(new MethodNode(Opcodes.ACC_PUBLIC,"render","()V",null,null));
            assertEquals(0, JetpackGuard.proof(node, Set.of()));
        }
    }

    @Test void aKnownClassNameAloneDoesNotEstablishCoverage() {
        var node = new ClassNode();
        node.name = "mekanism/client/particle/JetpackFlameParticle";
        node.superName = "net/minecraft/client/particle/FlameParticle";
        assertEquals(0, JetpackGuard.proof(node, Set.of()));
        assertFalse(JetpackGuard.accepts("example.client.particle.JetpackFlameParticle"));
    }

    @Test void radiationWithTheExpectedAgeGateStillRequiresItsLiveGammaCallback() {
        var node=new ClassNode();
        node.name="mekanism/client/particle/RadiationParticle";
        node.superName="net/minecraft/client/particle/SmokeParticle";
        String desc="(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V";
        var render=new MethodNode(Opcodes.ACC_PUBLIC,"render",desc,null,null);
        node.methods.add(render);
        var end=new Label();
        render.visitVarInsn(Opcodes.ALOAD,0);
        render.visitFieldInsn(Opcodes.GETFIELD,node.name,"age","I");
        render.visitJumpInsn(Opcodes.IFLE,end);
        render.visitVarInsn(Opcodes.ALOAD,0);
        render.visitVarInsn(Opcodes.ALOAD,1);
        render.visitVarInsn(Opcodes.ALOAD,2);
        render.visitVarInsn(Opcodes.FLOAD,3);
        render.visitMethodInsn(Opcodes.INVOKESPECIAL,node.superName,"render",desc,false);
        render.visitLabel(end);
        render.visitInsn(Opcodes.RETURN);
        assertEquals("fc8eda91cb5e90a1476505538f36fb31f9ef2b2e97fa698886e762e188603060",
                MethodFingerprint.fingerprint(node,"render"));
        var light=new MethodNode(Opcodes.ACC_PUBLIC,"getLightColor","(F)I",null,null);
        node.methods.add(light);
        light.visitIntInsn(Opcodes.SIPUSH,190);
        light.visitInsn(Opcodes.IRETURN);
        assertEquals(0,JetpackGuard.proof(node,Set.of()));
    }
}
