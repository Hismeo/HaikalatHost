package com.haikalat.host.bootstrap;

import com.mojang.logging.LogUtils;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import static com.haikalat.host.bootstrap.MethodFingerprint.fingerprint;
import static org.objectweb.asm.Opcodes.*;

/** Audited 1.21.1 / NeoForge 21.1.215 and 21.1.267. A single decision precedes any frame work. */
//TODO 都这么暴力的模组你还上守卫 hyw 给你其他模组报个警崩溃一下就不错了 还守卫
public final class FrameGuard {
    private static final int CLIENT = 1, GAME = 2, HAND = 4, GUI = 8, LAYERS = 16, BLIT = 32;
    private static final int REQUIRED = CLIENT | GAME | HAND | GUI | LAYERS | BLIT;
    private static final String ENTRY = "host$renderFrame";
    private static final String DESCRIPTOR = "(ZJZ)Z";
    private static final int CLEAR_COLOR_AND_DEPTH = 0x4100;

    private static final String RUN_TICK = "6dce9ce52500b1a129e76f44c2657d3d83eadf529541fbea92657726dc08dd80";
    private static final String RENDER_215 = "4911cbeba8091171f27d9d4302a592a4d663b607d78c3726d8ae8386e2ed5fef";
    private static final String RENDER_267 = "8e81641d8179b2cf7bcf4838ea75e6d594cdda1eed9781ea6e2e4ad17b76341e";

    private static volatile int verified;
    private static volatile boolean surfaceDelta;
    private static volatile boolean stockWindow, stockFlip, stockLight;

    private FrameGuard() {}

    public static boolean ready() {
        return verified == REQUIRED && WorldRendererGuard.accepted();
    }

    /** 21.1.267 passes delta ticks to overlays and screens. 21.1.215 passes partial ticks. */
    public static boolean surfaceDelta() { return surfaceDelta; }
    public static boolean splitWindow() { return stockWindow && stockFlip; }
    public static boolean splitLightmap() { return stockLight; }

    static synchronized void install(ClassNode node) {
        switch (node.name.substring(node.name.lastIndexOf('/') + 1)) {
            case "Minecraft" -> register(node, CLIENT, splice(node));
            case "GameRenderer" -> register(node, GAME, stockGame(node));
            case "ItemInHandRenderer" -> register(node, HAND, stockHands(node));
            case "Gui" -> register(node, GUI, matches(node, "render",
                    "712b4da5b132cf2d4ddd62b05f3d514ba1d2881c052fdfeb1cae74699e4133d9"));
            case "GuiLayerManager" -> register(node, LAYERS, stockLayers(node));
            case "RenderTarget" -> register(node, BLIT, stockBlit(node));
            case "LightTexture" -> stockLight = stockLightmap(node);
            case "Window" -> stockWindow = matches(node, "updateDisplay",
                    "12703b7a0673553c32cd0d41344641c9e0aab7cc326d9da7e31675021eb61fe2")
                    && matches(node, "updateFullscreen",
                    "a65377ceddeb70230b120ff809f9d4eb925022f941d6182eff01209ce3e987fb");
            case "RenderSystem" -> stockFlip = matches(node, "flipFrame",
                    "dcf108c2c4d20afcd564f2282d14ca9f58fa97efcec62ef31709e349d8415c7f");
            default -> throw new IllegalArgumentException(node.name);
        }
    }

    private static boolean stockLightmap(ClassNode node) {
        return matches(node, "updateLightTexture", "f74b4549e8dce0624b8940094611676d32a1550b17b8fe2c1dbd6c41706f3af4")
                && matches(node, "getDarknessGamma", "0dbecf9edea28d9d32261f0cfe1381a290e94820e89da555e8bc38f51b4a840e")
                && matches(node, "calculateDarknessScale", "f3f375601cb581767414fbd74e1961596abe2d841449f9134dc2c00f1c84cd74")
                && matches(node, "notGamma", "160f0ab3abb940d7fbea4b18d5b6cb921d32c219994576e053e1bc1625c3adab")
                && matches(node, "clampColor", "5d0ff24c666cf5ea6619493d267f62d88087eb604a3183972a06b26edf6aef20")
                && matches(node, "getBrightness", "2ebefa9f2ca928c80d551fb5fb6ba1e244ec49ede0d8a4292599a750de148878");
    }

    private static void register(ClassNode node, int bit, boolean accepted) {
        if (accepted) {
            verified |= bit;
        } else {
            verified &= ~bit;
            LogUtils.getLogger().warn("HaikalatHost leaves the client frame intact, modified {}", node.name);
        }
    }

    private static boolean matches(ClassNode node, String method, String expected) {
        return expected.equals(fingerprint(node, method));
    }

    private static boolean matches(ClassNode node, String method, String descriptor, String expected) {
        return expected.equals(fingerprint(node, method, descriptor));
    }

    private static boolean stockGame(ClassNode node) {
        String render = fingerprint(node, "render");
        surfaceDelta = RENDER_267.equals(render);
        return (surfaceDelta || RENDER_215.equals(render))
                && matches(node, "renderLevel", "32092cf7fa1d763faf6ca589b4487554054e23c6c8cbd331362cd078a50903a6")
                && matches(node, "resetProjectionMatrix", "00c6f39e2c022bb7e31c8de8e3bbb5b9fee94ab977f5951917bcbbba54da02df")
                && matches(node, "renderItemInHand", "1a09f1a73f210c1266d606ec2a7f22dff89653d55f4f83dd94ae512f04ca64d0");
    }

    private static boolean stockHands(ClassNode node) {
        return matches(node, "renderHandsWithItems", "ba3abf700d636e2a4a0d83a6e672627c82279f0f9ee3410ff4cf9f141603582f")
                && matches(node, "evaluateWhichHandsToRender", "0cf603be2a8ec172344f6a9736377ff964b4297e1332a3484b84133906bfae1f")
                && matches(node, "selectionUsingItemWhileHoldingBowLike",
                        "5a9ffe3e36552b9c83c769d7ce59b916e24bd6963e56a8b85cbda61c33259bdc")
                && matches(node, "isChargedCrossbow", "2a6c243c1fb94a8dd6ddf41ebb3c3688b2103d72fa8130dfe45dee5c8cc7b79d");
    }

    private static boolean stockLayers(ClassNode node) {
        return matches(node, "render", "f2013e83ffcf03f21d0886c058d9d7f719cb0b1a75cc55730fcbf78e650fb41c")
                && matches(node, "renderInner", "707fa18f10244aa41fc7f0c2946233cef9e711ae87b79337f512a2e1687dc03d");
    }

    private static boolean stockBlit(ClassNode node) {
        return matches(node, "blitToScreen", "(II)V",
                        "e074e854134b502f3a7963e25aa6f18bca66ab1806e644a372a350ab9df1b1c9")
                && matches(node, "blitToScreen", "(IIZ)V",
                        "fe99f12b49baea5c16834e8efdcb01e77b31e0395e0a8f248eb890b138ca6161")
                && matches(node, "_blitToScreen", "4bb95b76cd1890eef5a54f0ca8c60183be515d9f1282b6d9f59170434ee6b7ec");
    }

    /**
     * Both branch points have an empty operand stack. The audited runTick body pins renderLevel,
     * startNs and query to locals 1, 4 and 6. Declining continues at the original clear.
     */
    static boolean splice(ClassNode node) {
        if (!matches(node, "runTick", RUN_TICK)) return false;
        if (node.methods.stream().noneMatch(m -> m.name.equals(ENTRY) && m.desc.equals(DESCRIPTOR))) return false;
        var method = node.methods.stream()
                .filter(m -> m.name.equals("runTick") && m.desc.equals("(Z)V"))
                .findFirst().orElse(null);
        if (method == null) return false;

        IntInsnNode start = null;
        MethodInsnNode end = null;
        for (var insn : method.instructions) {
            if (insn instanceof IntInsnNode value && value.getOpcode() == SIPUSH
                    && value.operand == CLEAR_COLOR_AND_DEPTH) {
                start = value;
            }
            if (start != null && insn instanceof MethodInsnNode call && call.getOpcode() == INVOKEVIRTUAL
                    && call.name.equals("updateDisplay") && call.desc.equals("()V")) {
                end = call;
                break;
            }
        }
        if (end == null) return false;

        var resume = new LabelNode();
        var entry = new InsnList();
        entry.add(new VarInsnNode(ALOAD, 0));
        entry.add(new VarInsnNode(ILOAD, 1));
        entry.add(new VarInsnNode(LLOAD, 4));
        entry.add(new VarInsnNode(ILOAD, 6));
        entry.add(new MethodInsnNode(INVOKEVIRTUAL, node.name, ENTRY, DESCRIPTOR, false));
        entry.add(new JumpInsnNode(IFNE, resume));
        method.instructions.insertBefore(start, entry);
        method.instructions.insert(end, resume);
        method.maxStack = Math.max(method.maxStack, 5);
        return true;
    }
}
