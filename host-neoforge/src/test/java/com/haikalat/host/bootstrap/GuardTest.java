package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import static org.junit.jupiter.api.Assertions.*;

class GuardTest {
    @Test void replacementRenderersRetainOwnership() {
        for (String mod:new String[]{"sodium","embeddium","rubidium","iris","oculus","vulkanmod"})
            assertEquals(mod,HostOptions.replacement(mod::equals));
        assertNull(HostOptions.replacement("example"::equals));
    }

    @Test void unknownOrAmbiguousBodiesCannotClaimTheView() {
        var type=new ClassNode();
        type.name="test/World";
        assertEquals("missing",WorldRendererGuard.fingerprint(type,"renderLevel"));
        var m=new MethodNode(Opcodes.ACC_PUBLIC,"renderLevel","()V",null,null);
        m.visitInsn(Opcodes.RETURN);
        type.methods.add(m);
        String stock=WorldRendererGuard.fingerprint(type,"renderLevel");
        assertEquals(stock,WorldRendererGuard.fingerprint(type,"renderLevel"));
        assertFalse(WorldRendererGuard.stock(type));
        m.instructions.insert(new org.objectweb.asm.tree.InsnNode(Opcodes.NOP));
        assertNotEquals(stock,WorldRendererGuard.fingerprint(type,"renderLevel"));
        type.methods.add(new MethodNode(Opcodes.ACC_PUBLIC,"renderLevel","(I)V",null,null));
        assertEquals("overloaded",WorldRendererGuard.fingerprint(type,"renderLevel"));
    }
}
