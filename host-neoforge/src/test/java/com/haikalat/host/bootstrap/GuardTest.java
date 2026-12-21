package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;
import static org.junit.jupiter.api.Assertions.*;

class GuardTest {
    @Test void replacementRenderersRetainOwnership() {
        for (String mod : new String[]{"sodium", "embeddium", "rubidium", "iris", "oculus", "vulkanmod"}) {
            assertEquals(mod, HostOptions.replacement(mod::equals));
        }
        assertNull(HostOptions.replacement("example"::equals));
    }

    @Test void unknownOrAmbiguousBodiesCannotClaimTheView() {
        var type = new ClassNode();
        type.name = "test/World";
        assertEquals("missing", fingerprint(type, "renderLevel"));
        var method = new MethodNode(Opcodes.ACC_PUBLIC, "renderLevel", "()V", null, null);
        method.visitInsn(Opcodes.RETURN);
        type.methods.add(method);
        String stock = fingerprint(type, "renderLevel");
        assertEquals(stock, fingerprint(type, "renderLevel"));
        WorldRendererGuard.verify(type, false);
        assertFalse(WorldRendererGuard.accepted());

        method.instructions.insert(new InsnNode(Opcodes.NOP));
        String changed = fingerprint(type, "renderLevel");
        assertNotEquals(stock, changed);
        type.methods.add(new MethodNode(Opcodes.ACC_PUBLIC, "renderLevel", "(I)V", null, null));
        assertEquals("overloaded", fingerprint(type, "renderLevel"));
        assertEquals(changed, fingerprint(type, "renderLevel", "()V"));
    }

    @Test void onlyCompatibleWrappersBlockAnEntry() {
        var type = new ClassNode();
        type.name = "test/Client";
        var entry = new MethodNode(Opcodes.ACC_PUBLIC, "render", "(IZ)V", null, null);
        entry.visitInsn(Opcodes.RETURN);
        type.methods.add(entry);
        String stock = fingerprint(type, "render");
        var handler = new MethodNode(Opcodes.ACC_PRIVATE, "wrapMethod$foreign",
                "(FZLfixture/Operation;)V", null, null);
        type.methods.add(handler);
        assertEquals(stock, fingerprint(type, "render"));
        handler.desc = "(IZLfixture/Operation;)V";
        assertEquals("wrapped", fingerprint(type, "render"));
    }
}
