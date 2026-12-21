package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class GuiGuardTest {
    @Test void replacementRequiresStockTileLoopUvMathAndDraw() throws IOException {
        for (String name : new String[]{"blitTiledSprite", "blitSprite", "innerBlit", "pose"}) {
            var node = new ClassNode();
            try (var in = getClass().getResourceAsStream("/net/minecraft/client/gui/GuiGraphics.class")) {
                new ClassReader(in).accept(node, 0);
            }
            assertTrue(GuiGuard.stock(node, null));
            assertFalse(GuiGuard.stock(node, "host$tiles"));
            node.methods.stream().filter(m -> m.name.equals(name))
                    .forEach(m -> m.instructions.insert(new InsnNode(Opcodes.NOP)));
            assertFalse(GuiGuard.stock(node, null));
        }
    }
}
