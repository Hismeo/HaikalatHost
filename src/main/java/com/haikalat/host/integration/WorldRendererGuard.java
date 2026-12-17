package com.haikalat.host.integration;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.IdentityHashMap;

/** Compare bypassed method bodies at transformation time, never per frame. */
public final class WorldRendererGuard {
    // The four-argument overload only delegates. NeoForge's five-argument overload
    // contains the actual cell loop and invokes the additional geometry callbacks.
    public static final String SECTION_METHOD = "compile(Lnet/minecraft/core/SectionPos;"
            + "Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;"
            + "Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;";
    // Audited NeoForge 21.1.215 (development) and 21.1.267 (client).
    private static final String WORLD = "229d5dfbf1ea5f6a0653b3b927780c4a8d12cedaf30edaec5cc9fb66061b7d8d";
    private static final String LAYER = "f8ac319ef46a77e602cfdb4069abbbf0d39c2cc6e1b91212a8f9a0a8b0b95a38";
    private static final String COMPILE = "fac3b6d0a10d629c4b34423709600c0fe638b64fc7b996c9461f61e40dac448e";
    private static final String SETUP = "4c135bf4533e69088af4e588547bc5b8082965d83f3a457f269e15091a094573";
    private static final String PROPAGATE = "66161a91d6db43466d9fb35b666dc88cefd76d6a55459cc346438346149023a3";
    // These classes ship in the mapped client jar. ModDev recompiles them from sources,
    // producing different branches and stack operations for the same traversal.
    private static final String WALK_CLIENT = "f97a454a03d0476ad663178a326ae0153fce776f2750042ef60758390a2b5b6f";
    private static final String WALK_DEV = "50a715306ef5ab4f9ae09c49527e2024e296bde2a5dc8f64d639e62f6b3ce0f4";
    private static final String SOURCE_CLIENT = "73b3feae3e3b3d09fd39d4b196ba27d6f392600bd207d3691de0fe0583168b01";
    private static final String SOURCE_DEV = "44c62dd7ebd355c73a9faf5a7933f004e817cdf02b2d72d9bc1be8d995714b14";
    private static final String GET_COMPILED = "5e0563d42fe1f10149a1d2c7786d778cc2546ce866faef2447d7419d4c118150";
    private static final String IS_DIRTY = "ca1ffd53425e13262a2675aca7f5b0b35fdca4edef8b0bd27b83279ab829202e";
    private static final String SET_DIRTY = "f1121e44ce501d890b0f9db7a38dad8b6a65bc3ec4362f242ae98d03c9197635";
    private static final String GET_ORIGIN = "23e9af20c1a0d7575cc2427d5243c31eb95b6db163c1c6e9eafbe1c8b749238a";
    private static final String NEIGHBORS = "8f7e8472b659a629943fb309853ec16bffb51e27577b83e8c21f902ea381e03c";
    private static final String CAMERA_DISTANCE = "84db00bef26acf496f56540ff87a9b2537d478e789b26d8e495e11d687005675";
    private static final String CHUNK_EXISTS = "56681dfa37174290543618fdb2b614f3572430cd184778d195388061d9c8faaa";
    private static final String CANCEL_TASKS = "ecc0a872899d27ce73587425f989a0e007dc7568c5577c07bc605929245f9684";
    private static final String VIEW_DIRTY = "b67a0fbcd730c032f2581b24a35a25837cf7f8a0a40af9159f272b81955a6989";
    private static final String SECTION_COMPILE = "086b36b39381d8a706dc57a44c92bc654060ad1ffe7f86783f47ee640f93ca9e";
    private static final String ASYNC = "b320118988757d9023923070b40e84cc839ea6d7324cb8827f2897105494f749";
    private static final String CREATE_TASK = "9a4795b165247b1b2d331dc72248c91a26565fce3408f6e6ffab49a99bedf1cd";
    private static final String SCHEDULE = "284c4c4f1d6616af6c5c6f50c81048f3518a9f91a395968d63ce9240fed6be29";
    private static final String UPLOAD = "c739d1eacef2d4d732c1c08deca59a9f5c0aaaecb2e868b31e89c1789a56d1f3";
    private static final String REBUILD = "9000304a19892171bfbe6bd6851274dc999c443064b1e655038fee1f760acb70";
    private static final String SHADER_APPLY = "f222c0d4ed7471292fa8efb2b86546ceaf486da529ab2f13cc2b0911d416cf29";
    private static final String SHADER_CLEAR = "d940aa9d8d9549615be2ae32b8d1f74ce3c7f7579e024e2e010c7b70dae17ed3";
    private static final String BUFFER_BIND = "2ad5de38b9a860bd8d8458273d20ba59fd3e91d7dacd5ec62d691b74cd3c7759";
    private static final String BUFFER_DRAW = "df466775e26201b229538fd7398c40ad40b37503e18a85bf7acb23c481a2fd42";
    private static final String BUFFER_UNBIND = "9865b8acf251c1da685078ba0b7ffd4e4b1863c5376dc74cbbbcd4964bfa4c7d";
    private static volatile boolean accepted;
    private static volatile boolean stockPublication, stockDirty, stockShaderApply, stockShaderClear, stockBufferBindings;
    private static volatile boolean stockTasks, stockSchedule, stockRebuild, stockUpload;
    private static volatile boolean stockInvalidation, stockViewArea, stockCompiler, stockNeighbors, stockVisibility;
    private static volatile boolean stockGraph, stockNode;

    private WorldRendererGuard() {}

    static boolean accepted() { return accepted; }

    static void checkViewArea(ClassNode view) {
        stockViewArea = VIEW_DIRTY.equals(fingerprint(view, "setDirty"));
    }

    static void checkInvalidation(ClassNode section) {
        // Before our own dirty-epoch observer is injected.
        stockInvalidation = SET_DIRTY.equals(fingerprint(section, "setDirty"))
                && GET_ORIGIN.equals(fingerprint(section, "getOrigin"));
    }

    public static boolean stockLighting() { return stockDirty && stockInvalidation && stockViewArea; }

    static void checkVisibility(ClassNode renderer) {
        stockVisibility = SETUP.equals(fingerprint(renderer, "setupRender"))
                && PROPAGATE.equals(fingerprint(renderer, "addRecentlyCompiledSection"));
    }

    static void checkGraph(ClassNode graph) {
        String walk = fingerprint(graph, "runUpdates");
        stockGraph = WALK_CLIENT.equals(walk) || WALK_DEV.equals(walk);
    }

    static void checkNode(ClassNode node) {
        String source = fingerprint(node, "addSourceDirection");
        stockNode = SOURCE_CLIENT.equals(source) || SOURCE_DEV.equals(source);
    }

    public static boolean stockVisibility() { return stockVisibility && stockGraph && stockNode && stockPublication && accepted; }

    static void checkCompiler(ClassNode compiler) {
        String body = fingerprint(compiler, "compile", SECTION_METHOD.substring("compile".length()));
        stockCompiler = SECTION_COMPILE.equals(body);
        if (!stockCompiler && HostOptions.TERRAIN_STATS) {
            com.mojang.logging.LogUtils.getLogger().info("Haikalat preserving section compiler: compile={}", body);
        }
    }

    public static boolean stockCompiler() { return accepted && stockCompiler; }

    static void checkSection(ClassNode section, boolean stockChunks) {
        // getCompiled() must still be exactly compiled.get(), including after other mixins.
        stockPublication = GET_COMPILED.equals(fingerprint(section, "getCompiled"));
        stockDirty = IS_DIRTY.equals(fingerprint(section, "isDirty")) && knownDirtyWriters(section);
        stockNeighbors = stockChunks && NEIGHBORS.equals(fingerprint(section, "hasAllNeighbors"))
                && CAMERA_DISTANCE.equals(fingerprint(section, "getDistToPlayerSqr"))
                && CHUNK_EXISTS.equals(fingerprint(section, "doesChunkExistAt"))
                && CANCEL_TASKS.equals(fingerprint(section, "cancelTasks"));
        stockTasks = ASYNC.equals(fingerprint(section, "rebuildSectionAsync"))
                && CREATE_TASK.equals(fingerprint(section, "createCompileTask"));
    }

    public static boolean stockPublication() { return stockPublication; }
    public static boolean stockDirty() { return stockDirty; }

    static void checkDispatcher(ClassNode dispatcher) {
        stockSchedule = SCHEDULE.equals(fingerprint(dispatcher, "schedule"));
        stockUpload = UPLOAD.equals(fingerprint(dispatcher, "uploadAllPendingUploads"));
    }

    static void checkRebuildTask(ClassNode task) {
        stockRebuild = REBUILD.equals(fingerprint(task, "doTask"));
    }

    public static boolean stockTaskCreation() { return stockTasks && stockSchedule; }
    public static boolean stockNeighbors() { return stockNeighbors && stockTaskCreation() && stockRebuild; }
    public static boolean stockUploads() { return stockUpload && stockSchedule && stockRebuild; }
    public static boolean stockRebuild() { return stockRebuild; }

    private static boolean knownDirtyWriters(ClassNode section) {
        if (section.fields.stream().noneMatch(f -> f.name.equals("dirty") && (f.access & Opcodes.ACC_PRIVATE) != 0))
            return false;
        for (var method : section.methods) {
            if (method.name.equals("<init>") || method.name.equals("reset") || method.name.equals("setDirty")
                    || method.name.equals("setNotDirty")) continue;
            for (var op : method.instructions) {
                if (op instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD
                        && field.owner.equals(section.name) && field.name.equals("dirty")) return false;
            }
        }
        return true;
    }

    static void checkShader(ClassNode shader) {
        stockShaderApply = SHADER_APPLY.equals(fingerprint(shader, "apply"));
        stockShaderClear = SHADER_CLEAR.equals(fingerprint(shader, "clear"));
    }

    static void checkBuffer(ClassNode buffer) {
        stockBufferBindings = BUFFER_BIND.equals(fingerprint(buffer, "bind"))
                && BUFFER_DRAW.equals(fingerprint(buffer, "draw"))
                && BUFFER_UNBIND.equals(fingerprint(buffer, "unbind"));
    }

    public static boolean stockLayerCleanup() { return stockShaderClear && stockBufferBindings; }

    public static boolean stockShaderApply() { return stockShaderApply; }

    static boolean stock(ClassNode renderer) {
        return WORLD.equals(fingerprint(renderer, "renderLevel"))
                && LAYER.equals(fingerprint(renderer, "renderSectionLayer"))
                && COMPILE.equals(fingerprint(renderer, "compileSections"));
    }

    static void verify(ClassNode renderer) {
        accepted = stock(renderer);
        if (!accepted) {
            com.mojang.logging.LogUtils.getLogger().warn(
                    "Haikalat using compatibility renderer for unrecognized world methods (world={}, layer={}, compile={})",
                    fingerprint(renderer, "renderLevel"), fingerprint(renderer, "renderSectionLayer"),
                    fingerprint(renderer, "compileSections"));
        }
    }

    static void checkInjections(ClassNode renderer) {
        if (!accepted) return;
        // MixinExtras wraps the entry after standard injections. In world mode the three
        // stock bodies must still be intact, otherwise other mods' hooks must run.
        verify(renderer);
    }

    static String fingerprint(ClassNode renderer, String name) {
        return fingerprint(renderer, name, "");
    }

    private static String fingerprint(ClassNode renderer, String name, String descriptor) {
        MethodNode method = null;
        for (var candidate : renderer.methods) {
            if (!candidate.name.equals(name) || !descriptor.isEmpty() && !candidate.desc.equals(descriptor)) continue;
            if (method != null) return "overloaded";
            method = candidate;
        }
        if (method == null) return "missing";
        // Re-emit onto a fresh constant pool. Never pass live ASM labels to a second class writer.
        var labels = new IdentityHashMap<LabelNode, LabelNode>();
        for (var insn : method.instructions) if (insn instanceof LabelNode label) labels.put(label, new LabelNode());
        var writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, renderer.name, null, "java/lang/Object", null);
        var code = writer.visitMethod(Opcodes.ACC_PUBLIC, method.name, method.desc, null, null);
        code.visitCode();
        for (var block : method.tryCatchBlocks) {
            code.visitTryCatchBlock(labels.get(block.start).getLabel(), labels.get(block.end).getLabel(),
                    labels.get(block.handler).getLabel(), block.type);
        }
        for (var insn : method.instructions) {
            if (insn.getType() == AbstractInsnNode.LINE || insn.getType() == AbstractInsnNode.FRAME) continue;
            insn.clone(labels).accept(code);
        }
        code.visitMaxs(0, 0);
        code.visitEnd();
        writer.visitEnd();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(writer.toByteArray()));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
