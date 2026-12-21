package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;

import java.io.IOException;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ParticleGuardTest {
    @Test void foreignMixinsAndAlteredDrawsStayExternal() throws IOException {
        var node=new ClassNode();
        try (var in=getClass().getResourceAsStream("/net/minecraft/client/particle/SingleQuadParticle.class")) {
            new ClassReader(in).accept(node,0);
        }
        assertTrue(ParticleGuard.matches(node,Set.of()));
        assertFalse(ParticleGuard.matches(node,Set.of("net.minecraft.client.particle.TextureSheetParticle")));
        assertFalse(ParticleGuard.matches(node,Set.of("net/minecraft/client/particle/SingleQuadParticle")));
        node.methods.stream().filter(m->m.name.equals("renderVertex")).findFirst().orElseThrow()
                .instructions.insert(new InsnNode(Opcodes.NOP));
        assertFalse(ParticleGuard.matches(node,Set.of()));
    }
}
