package com.haikalat.host.bootstrap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.*;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.objectweb.asm.Opcodes.*;

class FrameGuardTest {
    private static ClassNode read(String name) throws IOException {
        var type = new ClassNode();
        try (var source = FrameGuardTest.class.getResourceAsStream("/" + name + ".class")) {
            assertNotNull(source);
            new ClassReader(source).accept(type, ClassReader.EXPAND_FRAMES);
        }
        return type;
    }

    private static ClassNode client() throws IOException { return read("net/minecraft/client/Minecraft"); }

    private static MethodNode tick(ClassNode type) {
        return type.methods.stream().filter(m -> m.name.equals("runTick")).findFirst().orElseThrow();
    }

    private static void addEntry(ClassNode type) {
        type.methods.add(new MethodNode(ACC_PUBLIC, "host$renderFrame", "(ZJZ)Z", null, null));
    }

    @Test void aModifiedLightmapKeepsItsOriginalUpdateIncludingTheUpload() throws IOException {
        var light = read("net/minecraft/client/renderer/LightTexture");
        FrameGuard.install(light);
        assertTrue(FrameGuard.splitLightmap());
        for (var name : List.of("updateLightTexture", "calculateDarknessScale", "getDarknessGamma",
                "notGamma", "getBrightness", "clampColor")) {
            var code = light.methods.stream().filter(m -> m.name.equals(name)).findFirst().orElseThrow().instructions;
            var foreign = new InsnNode(NOP);
            code.insert(foreign);
            FrameGuard.install(light);
            assertFalse(FrameGuard.splitLightmap());
            code.remove(foreign);
            FrameGuard.install(light);
            assertTrue(FrameGuard.splitLightmap());
        }
    }

    @Test void modifiedPollOrSwapRetainsTheNativeWindowPath() throws IOException {
        var window = read("com/mojang/blaze3d/platform/Window");
        var system = read("com/mojang/blaze3d/systems/RenderSystem");
        FrameGuard.install(window);
        FrameGuard.install(system);
        assertTrue(FrameGuard.splitWindow());
        for (var name : List.of("updateDisplay", "updateFullscreen", "flipFrame")) {
            var type = name.equals("flipFrame") ? system : window;
            var code = type.methods.stream().filter(m -> name.equals(m.name)).findFirst().orElseThrow().instructions;
            var foreign = new InsnNode(NOP);
            code.insert(foreign);
            FrameGuard.install(type);
            assertFalse(FrameGuard.splitWindow());
            code.remove(foreign);
            FrameGuard.install(type);
            assertTrue(FrameGuard.splitWindow());
        }
    }

    @Test void onlyAuditedCodeBranchesFromClearToFrameLimit() throws IOException {
        var type = client();
        assertFalse(FrameGuard.splice(type));
        addEntry(type);
        var method = tick(type);
        int original = method.instructions.size();
        assertTrue(FrameGuard.splice(type));
        assertFalse(FrameGuard.splice(type));
        assertEquals(original + 7, method.instructions.size());
        var entry = Arrays.stream(method.instructions.toArray()).filter(n -> n instanceof MethodInsnNode call
                && call.name.equals("host$renderFrame")).findFirst().orElseThrow();
        var jump = assertInstanceOf(JumpInsnNode.class, entry.getNext());
        assertEquals(IFNE, jump.getOpcode());
        assertEquals(16640, assertInstanceOf(IntInsnNode.class, jump.getNext()).operand);
        assertEquals("updateDisplay", assertInstanceOf(MethodInsnNode.class, jump.label.getPrevious()).name);
        var tail = jump.label.getNext();
        while (!(tail instanceof MethodInsnNode)) tail = tail.getNext();
        assertEquals("getFramerateLimit", ((MethodInsnNode) tail).name);
        assertEquals(6, assertInstanceOf(VarInsnNode.class, entry.getPrevious()).var);
        assertEquals(4, assertInstanceOf(VarInsnNode.class, entry.getPrevious().getPrevious()).var);
    }

    @Test void foreignInstructionsLeaveOriginalMethodUntouched() throws IOException {
        var type = client();
        addEntry(type);
        var method = tick(type);
        method.instructions.insert(new InsnNode(NOP));
        var original = method.instructions.toArray();
        assertFalse(FrameGuard.splice(type));
        assertArrayEquals(original, method.instructions.toArray());
    }

    @Test void eachBypassedStageCanIndependentlyDeclineTheFrame() throws IOException {
        var type = client();
        addEntry(type);
        FrameGuard.install(type);
        var world = read("net/minecraft/client/renderer/LevelRenderer");
        WorldRendererGuard.verify(world, false);
        var game = read("net/minecraft/client/renderer/GameRenderer");
        var hand = read("net/minecraft/client/renderer/ItemInHandRenderer");
        var hud = read("net/minecraft/client/gui/Gui");
        var layers = read("net/neoforged/neoforge/client/gui/GuiLayerManager");
        var target = read("com/mojang/blaze3d/pipeline/RenderTarget");
        for (var node : List.of(game, hand, hud, layers, target)) FrameGuard.install(node);
        assertTrue(FrameGuard.ready());
        assertFalse(FrameGuard.surfaceDelta());
        for (String method : List.of("render", "renderLevel", "resetProjectionMatrix", "renderItemInHand")) {
            rejectChange(game, method);
        }
        rejectChange(hand, "renderHandsWithItems");
        rejectChange(hand, "evaluateWhichHandsToRender");
        rejectChange(hand, "selectionUsingItemWhileHoldingBowLike");
        rejectChange(hand, "isChargedCrossbow");
        rejectChange(hud, "render");
        rejectChange(layers, "render");
        rejectChange(layers, "renderInner");
        rejectChange(target, "blitToScreen", "(II)V");
        rejectChange(target, "blitToScreen", "(IIZ)V");
        rejectChange(target, "_blitToScreen");
        var handler = new MethodNode(ACC_PRIVATE, "wrapMethod$test$foreign",
                "(Ljava/lang/Object;ZLfixture/Operation;Lfixture/Shared;)V", null, null);
        game.methods.add(handler);
        assertEquals("wrapped", MethodFingerprint.fingerprint(game, "render"));
        FrameGuard.install(game);
        assertFalse(FrameGuard.ready());
        game.methods.remove(handler);
        FrameGuard.install(game);
        assertTrue(FrameGuard.ready());

        // A wrapper on the world entry must also close the direct frame path. Only our own
        // world fallback can safely be bypassed by WorldRuntime.collect/draw.
        var level = world.methods.stream().filter(m -> m.name.equals("renderLevel")).findFirst().orElseThrow();
        var wrapper = new MethodNode(ACC_PRIVATE, "wrapMethod$test$host$view",
                level.desc.replace(")V", "Lfixture/Operation;)V"), null, null);
        world.methods.add(wrapper);
        WorldRendererGuard.verify(world, false);
        assertTrue(FrameGuard.ready());
        wrapper.name = "wrapMethod$test$foreign";
        WorldRendererGuard.verify(world, false);
        assertFalse(FrameGuard.ready());
        world.methods.remove(wrapper);
        WorldRendererGuard.verify(world, false);
        assertTrue(FrameGuard.ready());
    }

    @Test void dirtyHookChangesDisableOnlyBulkLighting() throws IOException {
        var world = read("net/minecraft/client/renderer/LevelRenderer");
        WorldRendererGuard.verify(world, false);
        assertTrue(WorldRendererGuard.accepted());
        assertTrue(WorldRendererGuard.bulkLighting());
        var dirty = world.methods.stream()
                .filter(m -> m.name.equals("setSectionDirty") && m.desc.equals("(III)V"))
                .findFirst().orElseThrow();
        dirty.instructions.insert(new InsnNode(NOP));
        WorldRendererGuard.verify(world, false);
        assertFalse(WorldRendererGuard.bulkLighting());
        assertTrue(WorldRendererGuard.accepted());
    }

    private static void rejectChange(ClassNode type, String method) {
        rejectChange(type, method, null);
    }

    private static void rejectChange(ClassNode type, String method, String descriptor) {
        var code = type.methods.stream()
                .filter(m -> m.name.equals(method) && (descriptor == null || m.desc.equals(descriptor)))
                .findFirst().orElseThrow().instructions;
        var extra = new InsnNode(NOP);
        code.insert(extra);
        FrameGuard.install(type);
        assertFalse(FrameGuard.ready(), method);
        code.remove(extra);
        FrameGuard.install(type);
        assertTrue(FrameGuard.ready(), method);
    }
}
