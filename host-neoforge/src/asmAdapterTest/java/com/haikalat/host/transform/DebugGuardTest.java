package com.haikalat.host.transform;

import com.haikalat.host.transform.match.Signature;
import com.haikalat.host.transform.rewrite.DebugGuard;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class DebugGuardTest {
    private static final String EVENT = "net/neoforged/neoforge/client/event/RenderLevelStageEvent";

    private static ClassNode monitor() {
        var c = new ClassNode();
        c.name = "net/neoforged/neoforge/client/ParticleBoundsDebugRenderer";
        c.superName = "java/lang/Object";
        c.fields.add(new FieldNode(ACC_STATIC,"enabled","Z",null,null));
        var m = new MethodNode(ACC_PUBLIC | ACC_STATIC, "onRenderLevelStage", "(L"+EVENT+";)V",null,null);
        m.visibleAnnotations = List.of(new AnnotationNode("Lnet/neoforged/bus/api/SubscribeEvent;"));
        var disabled = new LabelNode();
        var active = new LabelNode();
        var code = m.instructions;
        m.visitFieldInsn(GETSTATIC,c.name,"enabled","Z");
        code.add(new JumpInsnNode(IFEQ,disabled));
        m.visitVarInsn(ALOAD,0);
        m.visitMethodInsn(INVOKEVIRTUAL,EVENT,"getStage","()L"+EVENT+"$Stage;",false);
        m.visitFieldInsn(GETSTATIC,EVENT+"$Stage","AFTER_PARTICLES","L"+EVENT+"$Stage;");
        code.add(new JumpInsnNode(IF_ACMPEQ,active));
        code.add(disabled);
        m.visitInsn(RETURN);
        code.add(active);
        m.visitMethodInsn(INVOKESTATIC,"example/Other","run","()V",false);
        m.visitInsn(RETURN);
        c.methods.add(m);
        return c;
    }

    @Test void guardIsOnlyOnTheTakenBranchAndCannotBeInsertedTwice() {
        var node = monitor();
        assertFalse(Signature.eligible(node.name));
        assertTrue(DebugGuard.rewrite(node));
        var code = node.methods.getFirst().instructions;
        assertEquals(RETURN,code.get(7).getOpcode());
        assertSame(code.get(8),((JumpInsnNode)code.get(5)).label);
        var site = (MethodInsnNode)code.get(9);
        assertEquals(Signature.BRIDGE,site.owner);
        assertEquals("beforeUnknown",site.name);
        assertEquals("run",((MethodInsnNode)code.get(10)).name);
        assertFalse(DebugGuard.rewrite(node));
    }

    @Test void changedEntryOrWrongBranchOrAnotherSubscriberIsNotPatched() {
        var changed = monitor();
        changed.methods.getFirst().instructions.insert(new MethodInsnNode(INVOKESTATIC,"test","sideEffect","()V",false));
        assertFalse(DebugGuard.rewrite(changed));
        var wrong = monitor();
        var code = wrong.methods.getFirst().instructions;
        ((JumpInsnNode)code.get(1)).label = (LabelNode)code.get(8);
        assertFalse(DebugGuard.rewrite(wrong));
        assertEquals(11,code.size());
        var other = monitor();
        other.methods.add(monitor().methods.getFirst());
        assertFalse(DebugGuard.rewrite(other));
    }
}
