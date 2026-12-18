package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.SectionBufferAccessor;
import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.shaders.ProgramManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static net.neoforged.neoforge.client.event.RenderLevelStageEvent.Stage.*;
import static org.lwjgl.opengl.GL45C.*;
import static org.lwjgl.opengl.GL46C.GL_VERTICES_SUBMITTED;

/** A third-party mod's view of the render loop, driven only for four fully built fixed views. */
final class SemanticsProbe {
    private static final List<RenderLevelStageEvent.Stage> STAGES = List.of(AFTER_SKY, AFTER_SOLID_BLOCKS,
            AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS, AFTER_CUTOUT_BLOCKS, AFTER_ENTITIES, AFTER_BLOCK_ENTITIES,
            AFTER_TRANSLUCENT_BLOCKS, AFTER_TRIPWIRE_BLOCKS, AFTER_PARTICLES, AFTER_WEATHER, AFTER_LEVEL);
    private static final String[] LABELS = {"initial", "resized", "reloaded", "second-world"};
    private static final int MARKER_COLOR = 0xff46b9d1;
    private static final int SSBO_SLOTS = 3;
    private static final boolean SODIUM = Boolean.getBoolean("hostperf.expectSodium");
    private static final boolean RESORT = Boolean.getBoolean("hostperf.resort");
    private static final boolean SWITCH_GRAPHICS = Boolean.getBoolean("hostperf.switchGraphics");
    private static final GraphicsStatus[] QUALITY = {
            GraphicsStatus.FANCY, GraphicsStatus.FABULOUS, GraphicsStatus.FAST, GraphicsStatus.FANCY
    };
    private static final boolean CAMERA_STEP = Boolean.getBoolean("hostperf.cameraStep");
    private static final double STEP_DISTANCE = Double.parseDouble(System.getProperty("hostperf.stepDistance", "0.1875"));
    private static final boolean TRIPWIRE = Boolean.getBoolean("hostperf.tripwire");
    private static final boolean SHARED = Boolean.getBoolean("hostperf.sharedVbo");
    private static final boolean REJECTED_CLOSE = Boolean.getBoolean("hostperf.rejectedClose");
    private static final boolean RELINK = Boolean.getBoolean("hostperf.relink");
    private static final boolean POST_BOUNDARY = Boolean.getBoolean("hostperf.postBoundary");
    private final StringBuilder trace = new StringBuilder("checkpoint,event,target,width,height\n");
    private final StringBuilder geometry = new StringBuilder("checkpoint,vertices_submitted\n");
    private final StringBuilder wires = new StringBuilder("checkpoint,vertices_submitted\n");
    private final StringBuilder shared = new StringBuilder("checkpoint,origin,indices,vertices_submitted,uniform_checks\n");
    private final StringBuilder storage = new StringBuilder(
            "checkpoint,sections,virtual_sections,private_bytes,shared_bytes,arena_bytes,external_virtual\n");
    private final List<RenderLevelStageEvent.Stage> events = new ArrayList<>();
    private final int[] markerBuffers = new int[2 + SSBO_SLOTS], oldIndexed = new int[SSBO_SLOTS];
    private final long[] oldStart = new long[SSBO_SLOTS], oldSize = new long[SSBO_SLOTS];
    private int checkpoint, offset, oldIndirect, oldStorage, query;
    private boolean armed, complete, tailPending, tailDrawn;
    private boolean cameraStepped;
    private boolean primingVisibility;
    private CompletableFuture<Void> reload;
    private Vec3 resortTarget;
    private int resortUploads;
    private long hostSortStart = -1;
    private final java.util.Map<Long,Long> sortedSections = new java.util.HashMap<>();
    private CompletableFuture<Void> teleport;
    private final IdentityHashMap<VertexBuffer, Boolean> sortedBuffers = new IdentityHashMap<>();
    private ClientLevel firstWorld;
    private Throwable failure;

    /** Move only on the actual readback frame, after a steady resident view has been established. */
    double captureOffset() {
        if (!CAMERA_STEP || !armed) return 0;
        cameraStepped = true;
        // Compare the same view before/after reload and again on returning to the spawn point.
        return checkpoint == 0 || checkpoint == 3 ? STEP_DISTANCE : -STEP_DISTANCE;
    }

    // Temporarily unregister the observer itself. Its normal GL queries must force a
    // handoff, which would otherwise hide bugs in the merged path at every checkpoint.
    private static final boolean QUIET_FRAME = Boolean.getBoolean("hostperf.quietFrame");
    private final java.util.function.Consumer<RenderLevelStageEvent> observer = this::stage;
    private boolean quietPending, quietCaptured;
    private HostSections.Work beforeQuiet;

    void observe() {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, observer);
    }

    void beforeWorld() {
        if (quietPending) beforeQuiet = HostSections.Work.sample(Minecraft.getInstance().levelRenderer);
    }

    void afterWorld() {
        if (!quietPending) return;
        Minecraft game = Minecraft.getInstance();
        var target = game.getMainRenderTarget();
        var after = HostSections.Work.sample(game.levelRenderer);
        require(beforeQuiet != null, "missing quiet frame entry");
        System.out.println("HOSTPERF QUIET " + LABELS[checkpoint]
                + " callbacks=" + (after.callbacks() - beforeQuiet.callbacks())
                + " handoffs=" + (after.handoffs() - beforeQuiet.handoffs())
                + " submissions=" + (after.submissions() - beforeQuiet.submissions()));
        capture(target.getColorTextureId(), target.getDepthTextureId(), target.width, target.height, "-quiet");
        require(glGetError() == GL_NO_ERROR, "quiet frame GL error");
        quietPending = false;
        quietCaptured = true;
    }

    private void stage(RenderLevelStageEvent event) {
        require(!quietPending, "stage observer remained registered during the quiet frame");
        if (!armed || failure != null) return;
        try {
            Minecraft game = Minecraft.getInstance();
            var target = game.getMainRenderTarget();
            var particles = game.levelRenderer.getParticlesTarget();
            if (SWITCH_GRAPHICS) {
                boolean separate = QUALITY[checkpoint] == GraphicsStatus.FABULOUS;
                require(game.options.graphicsMode().get() == QUALITY[checkpoint], "graphics mode did not change");
                require(Minecraft.useShaderTransparency() == separate && (particles != null) == separate
                        && (game.levelRenderer.getTranslucentTarget() != null) == separate,
                        "stale transparency targets after graphics switch at " + LABELS[checkpoint]);
            }
            int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            var stage = event.getStage();
            events.add(stage);
            log(stage.toString(), targetName(game, draw));
            // Correct pixels alone cannot distinguish takeover from an intact fallback.
            // Inspect only the 11 callbacks on each readback frame, never measured frames.
            int owners = StackWalker.getInstance().walk(stack -> stack.mapToInt(frame -> switch (frame.getClassName()) {
                case "com.haikalat.host.renderer.world.WorldRenderer" -> switch (frame.getMethodName()) {
                    case "render" -> 1;
                    case "layer" -> 2;
                    default -> 0;
                };
                case "com.haikalat.host.renderer.terrain.NativeTerrainRenderer" -> frame.getMethodName().equals("drawWorld") ? 2 : 0;
                default -> 0;
            }).reduce(0, (a, b) -> a | b));
            System.out.println("HOSTPERF WORLD_STAGE " + LABELS[checkpoint] + " " + events.size() + " " + owners);
            require(glGetError() == GL_NO_ERROR, "GL error at " + stage);
            if (stage == AFTER_SKY) {
                SceneFixture.begin();
                ParticleFixture.install();
                require(!CAMERA_STEP || cameraStepped, "readback did not run the camera step");
                bindSentinels();
                if (query == 0) query = glCreateQueries(GL_VERTICES_SUBMITTED);
                // A third party already sampling this target owns its query.
                if (glGetQueryi(GL_VERTICES_SUBMITTED, GL_CURRENT_QUERY) == 0) {
                    glBeginQuery(GL_VERTICES_SUBMITTED, query);
                }
            }
            if (stage == AFTER_SOLID_BLOCKS) {
                if (glGetQueryi(GL_VERTICES_SUBMITTED, GL_CURRENT_QUERY) == query) {
                    glEndQuery(GL_VERTICES_SUBMITTED);
                    geometry.append(LABELS[checkpoint]).append(',')
                            .append(glGetQueryObjectui64(query, GL_QUERY_RESULT)).append('\n');
                }
                checkAndRestoreBindings();
                require(draw == target.frameBufferId, "solid event was not on the main framebuffer");
                recordSolidInputs(game, event);
                capture(target.getColorTextureId(), target.getDepthTextureId(), target.width, target.height, "");
                bindSentinels();
            }
            if (stage == AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS || stage == AFTER_CUTOUT_BLOCKS) {
                checkAndRestoreBindings();
                require(draw == target.frameBufferId, "cutout event was not on the main framebuffer");
                String suffix = stage == AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS ? "-cutout-mipped" : "-cutout";
                capture(target.getColorTextureId(), target.getDepthTextureId(), target.width, target.height, suffix);
                if (stage == AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS) bindSentinels();
            }
            if (stage == AFTER_ENTITIES) SceneFixture.verify();
            if (stage == AFTER_BLOCK_ENTITIES && !SODIUM) {
                if (SceneFixture.captureObjects()) capture(target.getColorTextureId(), target.getDepthTextureId(),
                        target.width, target.height, "-objects");
                bindSentinels();
            }
            if (stage == AFTER_TRANSLUCENT_BLOCKS && !SODIUM) {
                checkAndRestoreBindings();
                var layerTarget = Minecraft.useShaderTransparency() ? game.levelRenderer.getTranslucentTarget() : target;
                require(layerTarget != null && draw == layerTarget.frameBufferId, "wrong translucent event target");
                capture(layerTarget.getColorTextureId(), layerTarget.getDepthTextureId(), layerTarget.width, layerTarget.height,
                        "-translucent");
                // Only in Fabulous are these two events adjacent, without an intervening endBatch.
                if (TRIPWIRE) {
                    require(Minecraft.useShaderTransparency() && glGetQueryi(GL_VERTICES_SUBMITTED, GL_CURRENT_QUERY) == 0,
                            "Tripwire query requires the stock Fabulous path");
                    glBeginQuery(GL_VERTICES_SUBMITTED, query);
                }
            }
            if (stage == AFTER_TRIPWIRE_BLOCKS && TRIPWIRE) {
                require(glGetQueryi(GL_VERTICES_SUBMITTED, GL_CURRENT_QUERY) == query, "Tripwire query interrupted");
                glEndQuery(GL_VERTICES_SUBMITTED);
                long submitted = glGetQueryObjectui64(query, GL_QUERY_RESULT);
                require((submitted > 0) == (checkpoint == 1 || checkpoint == 2),
                        "Unexpected Tripwire vertex count at " + LABELS[checkpoint] + ": " + submitted);
                wires.append(LABELS[checkpoint]).append(',').append(submitted).append('\n');
            }
            if (stage == AFTER_PARTICLES) {
                ParticleFixture.restore();
                require(draw == (particles == null ? target : particles).frameBufferId, "wrong particles event target");
                var vertices = game.renderBuffers().bufferSource().getBuffer(RenderType.debugFilledBox());
                vertices.addVertex(-.3f, -.3f, -4).setColor(MARKER_COLOR);
                vertices.addVertex(.3f, -.3f, -4).setColor(MARKER_COLOR);
                vertices.addVertex(-.3f, .3f, -4).setColor(MARKER_COLOR);
                vertices.addVertex(.3f, .3f, -4).setColor(MARKER_COLOR);
                tailPending = true;
            }
            if (stage == AFTER_WEATHER) require(tailPending && !tailDrawn, "shared tail was consumed before weather");
            if (stage == AFTER_LEVEL) {
                require(events.equals(STAGES), "unexpected stages: " + events);
                require(tailDrawn && !tailPending, "shared tail was not consumed before AFTER_LEVEL");
                capture(target.getColorTextureId(), 0, target.width, target.height, "-composited");
                if (POST_BOUNDARY && checkpoint == 0) blur(game, "event");
                armed = false;
                complete = true;
            }
            require(glGetError() == GL_NO_ERROR, "probe GL error after " + stage);
        } catch (RuntimeException | AssertionError problem) {
            failure = problem;
        }
    }

    void draw(MeshData mesh) {
        if (!armed || !tailPending || failure != null) return;
        var state = mesh.drawState();
        if (state.format() != DefaultVertexFormat.POSITION_COLOR || state.mode() != VertexFormat.Mode.TRIANGLE_STRIP
                || state.vertexCount() != 4) return;
        var data = mesh.vertexBuffer();
        int color = data.position() + 3 * Float.BYTES;
        if (Byte.toUnsignedInt(data.get(color)) != (MARKER_COLOR >> 16 & 255)
                || Byte.toUnsignedInt(data.get(color + 1)) != (MARKER_COLOR >> 8 & 255)
                || Byte.toUnsignedInt(data.get(color + 2)) != (MARKER_COLOR & 255)) return;
        Minecraft game = Minecraft.getInstance();
        int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        tailPending = false;
        tailDrawn = true;
        log("shared-tail-draw", targetName(game, draw));
        if (draw != game.getMainRenderTarget().frameBufferId || events.getLast() != AFTER_WEATHER) {
            failure = new IllegalStateException("shared tail did not submit to the main target after AFTER_WEATHER");
        }
    }

    boolean armWhenReady(Minecraft game, boolean settled) {
        if (teleport != null && teleport.isDone()) teleport.join();
        if (failure != null) throw new IllegalStateException("Semantic probe failed at " + LABELS[checkpoint], failure);
        if (complete) return true;
        if (armed || !settled || (reload != null && !reload.isDone())) return false;
        require(!primingVisibility, "attempted to read back a priming view");
        if (hostSortStart>=0 && checkpoint==1) {
            var host=HostSections.active(game.levelRenderer);
            if (host!=null) {
                long updates=0;
                if (sortedSections.isEmpty()) updates=host.indexUpdates()-hostSortStart;
                else for (var entry : sortedSections.entrySet()) {
                    long current=host.indexUpdates(entry.getKey());
                    require(current>=entry.getValue(),"Resort lost a section from the original visible set");
                    updates+=current-entry.getValue();
                }
                resortUploads=Math.toIntExact(updates);
            }
        }
        if (RESORT && checkpoint == 1 && (resortTarget == null || game.player.position().distanceToSqr(resortTarget) > 0.01
                || resortUploads == 0)) {
            return false;
        }
        if (reload != null) reload.join();
        if (checkpoint == 0) firstWorld = game.level;
        require((checkpoint < 3) == (game.level == firstWorld), "unexpected world identity change");
        var window = game.getWindow();
        int wantedWidth = Integer.getInteger("hostperf.width", 1280);
        if (checkpoint == 1 || checkpoint == 2) wantedWidth = reduced(wantedWidth);
        var target = game.getMainRenderTarget();
        if (window.getWidth() != wantedWidth) return false;
        require(target.width == window.getWidth() && target.height == window.getHeight(), "stale main framebuffer dimensions");
        if (QUIET_FRAME) {
            if (quietPending) return false;
            if (!quietCaptured) {
                net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(observer);
                quietPending = true;
                return false;
            }
            observe();
            quietCaptured = false;
        }
        events.clear();
        tailDrawn = false;
        cameraStepped = false;
        armed = true;
        System.out.println("HOSTPERF CAPTURE " + progress(game));
        return false;
    }

    String progress(Minecraft game) {
        return "checkpoint=" + LABELS[checkpoint] + " armed=" + armed + " stages=" + events.size()
                + " window=" + game.getWindow().getWidth() + "x" + game.getWindow().getHeight()
                + " reloadPending=" + (reload != null && !reload.isDone())
                + " player=" + (game.player == null ? null : game.player.position())
                + " target=" + resortTarget + " teleportPending=" + (teleport != null && !teleport.isDone())
                + " indexUploads=" + resortUploads;
    }

    /** The caller resets fixture configuration when this method opens the next world. */
    boolean advance(Minecraft game) throws IOException {
        complete = false;
        if (SWITCH_GRAPHICS && checkpoint+1 < QUALITY.length) {
            var quality = QUALITY[checkpoint+1];
            game.options.graphicsMode().set(quality);
            game.levelRenderer.allChanged();
            System.out.println("HOSTPERF graphics switch to " + quality.name());
        }
        switch (checkpoint++) {
            case 0 -> {
                if (POST_BOUNDARY) blur(game, "standalone");
                if (RELINK) relinkSolid();
                game.getWindow().setWindowed(reduced(Integer.getInteger("hostperf.width", 1280)),
                        reduced(Integer.getInteger("hostperf.height", 720)));
            }
            case 1 -> {
                sortedBuffers.clear();
                reload = game.reloadResourcePacks();
            }
            case 2 -> {
                game.level.disconnect();
                game.disconnect(new TitleScreen());
                game.getWindow().setWindowed(Integer.getInteger("hostperf.width", 1280), Integer.getInteger("hostperf.height", 720));
                game.createWorldOpenFlows().openWorld("FixtureSecond", () -> failure = new IllegalStateException("second fixture could not open"));
            }
            case 3 -> {
                glDeleteBuffers(markerBuffers);
                glDeleteQueries(query);
                Files.writeString(Path.of("semantics.csv"), trace);
                Files.writeString(Path.of("solid-geometry.csv"), geometry);
                if (TRIPWIRE) Files.writeString(Path.of("tripwire-geometry.csv"), wires);
                if (SHARED) {
                    Files.writeString(Path.of("shared-geometry.csv"), shared);
                    Files.writeString(Path.of("solid-storage.csv"), storage);
                }
                if (RESORT) Files.writeString(Path.of("resort-uploads.txt"), resortUploads + "\n");
                return true;
            }
            default -> throw new AssertionError(checkpoint);
        }
        return false;
    }

    boolean switchingWorld() { return checkpoint == 3; }

    /** Execute the same stock six-pass chain inside AFTER_LEVEL and outside all stage dispatch. */
    private static void blur(Minecraft game, String scope) {
        final int size = 32, bytes = size * size * 4;
        int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4];
        glGetIntegerv(GL_VIEWPORT, viewport);
        require(!glIsEnabled(GL_SCISSOR_TEST) && glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING) == 0
                && glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING) == 0, "unexpected blur boundary state");
        var pixels = MemoryUtil.memAlloc(bytes);
        TextureTarget target = null;
        System.out.println("HOSTPERF BLUR begin " + scope);
        try {
            target = new TextureTarget(size, size, true, Minecraft.ON_OSX);
            try (var chain = new PostChain(game.getTextureManager(), game.getResourceManager(), target,
                    ResourceLocation.withDefaultNamespace("shaders/post/blur.json"))) {
                chain.resize(size, size);
                for (int i = 0; i < size * size; i++) {
                    pixels.put((byte) (i % size < size / 2 ? 0 : 255)).put((byte) 77).put((byte) 138).put((byte) 255);
                }
                glTextureSubImage2D(target.getColorTextureId(), 0, 0, 0, size, size, GL_RGBA, GL_UNSIGNED_BYTE, pixels.flip());
                require(glGetQueryi(GL_VERTICES_SUBMITTED, GL_CURRENT_QUERY) == 0, "blur overlapped another query");
                int blurQuery = glCreateQueries(GL_VERTICES_SUBMITTED);
                try {
                    glBeginQuery(GL_VERTICES_SUBMITTED, blurQuery);
                    try {
                        chain.process(0.25F);
                    } finally {
                        glEndQuery(GL_VERTICES_SUBMITTED);
                    }
                    long vertices = glGetQueryObjectui64(blurQuery, GL_QUERY_RESULT);
                    System.out.println("HOSTPERF BLUR vertices " + scope + " " + vertices);
                    require(vertices == 6 * 6, "expected six blur quads");
                } finally {
                    glDeleteQueries(blurQuery);
                }
                glGetTextureImage(target.getColorTextureId(), 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
                int middle = Byte.toUnsignedInt(pixels.get((size * size / 2 + size / 2) * 4));
                require(middle > 0 && middle < 255 && pixels.get(0) != pixels.get((size - 1) * 4),
                        "isolated blur did not draw a gradient");
                var copy = new byte[bytes];
                pixels.get(0, copy);
                writePixels("post-" + scope + ".rgba", copy);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } finally {
            MemoryUtil.memFree(pixels);
            if (target != null) target.destroyBuffers();
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
            RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        }
        require(glGetError() == GL_NO_ERROR, "GL error during " + scope + " blur");
        System.out.println("HOSTPERF BLUR end " + scope);
    }

    /** Re-link the same program in this isolated client. The normal resource reload replaces it later. */
    private static void relinkSolid() {
        var shader = GameRenderer.getRendertypeSolidShader();
        require(shader != null, "missing Solid shader at relink");
        int program = shader.getId();
        require(program > 0 && glGetInteger(GL_CURRENT_PROGRAM) != program
                && glGetProgrami(program, GL_ATTACHED_SHADERS) == 2 && glGetError() == GL_NO_ERROR,
                "expected an inactive stock Solid program with two stages");
        int[] stages = new int[2];
        glGetAttachedShaders(program, new int[1], stages);
        for (int stage : stages) {
            require(stage > 0 && glGetShaderi(stage, GL_DELETE_STATUS) == GL_FALSE, "non-reusable Solid stage");
        }
        String[] keys = {"ChunkOffset", "ModelViewMat", "ProjMat", "ColorModulator", "Sampler0", "Sampler2"};
        int[] locations = new int[keys.length];
        for (int i = 0; i < keys.length; i++) locations[i] = glGetUniformLocation(program, keys[i]);
        // ProgramManager attaches both stages itself. Attaching them twice is a GL error.
        for (int stage : stages) glDetachShader(program, stage);
        ProgramManager.linkShader(shader);
        require(shader.getId() == program && glGetProgrami(program, GL_LINK_STATUS) == GL_TRUE
                && glGetProgrami(program, GL_ATTACHED_SHADERS) == 2, "Solid relink failed");
        for (int i = 0; i < keys.length; i++) {
            require(locations[i] >= 0 && locations[i] == glGetUniformLocation(program, keys[i]),
                    "driver changed a vanilla Solid location at relink: " + keys[i]);
        }
        require(glGetError() == GL_NO_ERROR, "GL error during Solid relink");
        System.out.println("HOSTPERF RELINK solid same_program=" + program);
    }

    /** Don't spend vanilla's one-shot movement threshold on an empty post-resize view. */
    boolean beginResort(Minecraft game) {
        if (!RESORT || checkpoint != 1 || teleport != null) return false;
        if (game.getWindow().getWidth() != reduced(Integer.getInteger("hostperf.width", 1280))) return true;
        var host=HostSections.active(game.levelRenderer);
        int meshes;
        if (host!=null) {
            int[] count={0};
            host.visit(row -> {
                if (row.translucent()<=0) return;
                count[0]++;
                if (host.hasSectionIndices()) sortedSections.put(row.key(),host.indexUpdates(row.key()));
            });
            meshes=count[0];
            hostSortStart=host.indexUpdates();
        } else {
            for (var section : ((VisibleSectionsAccessor) game.levelRenderer).hostperf$visibleSections()) {
                if (!section.getCompiled().isEmpty(RenderType.translucent())) {
                    sortedBuffers.put(section.getBuffer(RenderType.translucent()), Boolean.TRUE);
                }
            }
            meshes=sortedBuffers.size();
        }
        require(meshes>0, "Resort fixture requires visible translucent geometry");
        var server = game.getSingleplayerServer();
        var id = game.player.getUUID();
        Vec3 target = resortTarget = game.player.position().add(2, 3, 2);
        System.out.println("HOSTPERF RESORT meshes=" + meshes + " target=" + target);
        teleport = server.submit(() -> {
            var player = server.getPlayerList().getPlayer(id);
            require(player != null, "Missing integrated player for resort");
            player.getAbilities().mayfly = true;
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
            player.setDeltaMovement(Vec3.ZERO);
            if (TRIPWIRE) {
                // This is the runner's private first save only. The second save starts empty again.
                var pos = BlockPos.containing(target.x - 3, target.y, target.z);
                var state = Blocks.TRIPWIRE.defaultBlockState()
                        .setValue(TripWireBlock.NORTH, true).setValue(TripWireBlock.SOUTH, true);
                require(server.overworld().setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE),
                        "Could not place tripwire");
            }
            player.connection.teleport(target.x, target.y, target.z, player.getYRot(), player.getXRot());
        });
        return true;
    }

    void uploadedIndices(VertexBuffer buffer) {
        if (checkpoint == 1 && sortedBuffers.containsKey(buffer)) resortUploads++;
    }
    private static int reduced(int size) { return Math.max(256, size / 2); }

    /** Correctness fixture only. A new world's first occlusion walk can race section
     * compilation. Prime the stock frustum with real meshes before requesting the
     * normal occlusion walk. Never manufacture a visible list or capture while priming. */
    boolean refreshVisibility(Minecraft game) {
        if (!SODIUM && !primingVisibility && game.smartCull) {
            game.smartCull = false;
            primingVisibility = true;
        } else if (primingVisibility) {
            game.smartCull = true;
            primingVisibility = false;
        }
        game.levelRenderer.needsUpdate();
        System.out.println("HOSTPERF GRAPH " + LABELS[checkpoint] + " priming=" + primingVisibility
                + " smartCull=" + game.smartCull);
        return !primingVisibility;
    }

    static long compiledSignature(Minecraft game) {
        // Sodium owns its own section lists and implements both public readiness queries.
        if (SODIUM) return game.levelRenderer.countRenderedSections();
        var host=HostSections.active(game.levelRenderer);
        if (host!=null) return host.signature();
        var renderer = (VisibleSectionsAccessor) game.levelRenderer;
        if (!OcclusionStatus.settled(renderer.hostperf$occlusion())) return 0;
        var sections = renderer.hostperf$visibleSections();
        long signature = 1;
        boolean hasSolid = false;
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            var compiled = section.getCompiled();
            signature = 31 * signature + section.getOrigin().asLong();
            signature = 31 * signature + System.identityHashCode(compiled);
            hasSolid |= !compiled.isEmpty(RenderType.solid());
        }
        return hasSolid ? signature : 0;
    }

    private void recordSolidInputs(Minecraft game, RenderLevelStageEvent event) {
        if (SODIUM) return;
        var sections = ((VisibleSectionsAccessor) game.levelRenderer).hostperf$visibleSections();
        var camera = event.getCamera();
        var text = new StringBuilder("camera=").append(camera.getPosition())
                .append(" yaw=").append(camera.getYRot()).append(" pitch=").append(camera.getXRot()).append('\n');
        var geometry = new StringBuilder("x,y,z,indices\n");
        VertexBuffer reusable = null;
        boolean externalVirtual = false;
        BlockPos last = null;
        long key = Long.MAX_VALUE;
        var host=HostSections.active(game.levelRenderer);
        if (host!=null) {
            require(!SHARED,"The shared-VBO fixture requires a legacy Minecraft VBO");
            require(sections.isEmpty() && game.levelRenderer.getSectionRenderDispatcher()==null
                    && ((VisibleSectionsAccessor)game.levelRenderer).hostperf$viewArea()==null,
                    "Host and stock terrain owners are both live");
            host.visit(row -> {
                if (row.solid()==0) return;
                text.append(row.x()).append(',').append(row.y()).append(',').append(row.z()).append('\n');
                geometry.append(row.x()).append(',').append(row.y()).append(',').append(row.z())
                        .append(',').append(row.solid()).append('\n');
            });
            System.out.println("HOSTPERF STOCK_TERRAIN dispatcher=0 viewArea=0 sections=0");
        }
        for (var section : sections) {
            if (section.getCompiled().isEmpty(RenderType.solid())) continue;
            var pos = section.getOrigin();
            text.append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ()).append('\n');
            var buffer = section.getBuffer(RenderType.solid());
            var source = (SectionBufferAccessor) buffer;
            geometry.append(pos.getX()).append(',').append(pos.getY()).append(',').append(pos.getZ())
                    .append(',').append(source.hostperf$indexCount()).append('\n');
            last = pos;
            if (SHARED && source.hostperf$indexCount() > 0) {
                if (pos.asLong() < key) {
                    key = pos.asLong();
                    reusable = buffer;
                    externalVirtual = glGetVertexArrayIndexedi(source.hostperf$vao(), 0, GL_VERTEX_BINDING_BUFFER)
                            != source.hostperf$privateBuffer();
                }
            }
        }
        if (SHARED) {
            drawSharedBuffer(game, event, reusable, key, last);
            var inventory = VertexInventory.capture(game, LABELS[checkpoint]);
            storage.append(LABELS[checkpoint]).append(',').append(inventory.visible()).append(',').append(inventory.virtual())
                    .append(',').append(inventory.privateBytes()).append(',').append(inventory.sharedBytes())
                    .append(',').append(inventory.capacity()).append(',').append(externalVirtual).append('\n');
        }
        try {
            Files.writeString(Path.of(LABELS[checkpoint] + "-solid-inputs.txt"), text);
            Files.writeString(Path.of(LABELS[checkpoint] + "-solid-indices.csv"), geometry);
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        }
    }

    /** An external consumer draws the exact Minecraft VBO just used by the terrain layer.
     * Suppress rasterization, not the draw: the main attachment must remain unchanged. */
    private void drawSharedBuffer(Minecraft game, RenderLevelStageEvent event, VertexBuffer buffer, long key, BlockPos last) {
        var shader = GameRenderer.getRendertypeSolidShader();
        require(buffer != null && !buffer.isInvalid() && buffer.getFormat() == DefaultVertexFormat.BLOCK
                && shader != null && shader == RenderSystem.getShader(), "missing original section VBO or shader");
        if (REJECTED_CLOSE) {
            // Stock 1.21.1 checks the thread before issuing the first GL deletion.
            // A rejected close must leave the VAO and its Host range intact.
            var rejected = new CompletableFuture<Boolean>();
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    buffer.close();
                    rejected.complete(false);
                } catch (IllegalStateException wrongThread) {
                    rejected.complete(Arrays.stream(wrongThread.getStackTrace()).anyMatch(frame ->
                            frame.getClassName().equals(RenderSystem.class.getName())
                                    && frame.getMethodName().equals("assertOnRenderThread")));
                } catch (Throwable failure) {
                    rejected.completeExceptionally(failure);
                }
            });
            require(rejected.orTimeout(3, java.util.concurrent.TimeUnit.SECONDS).join() && !buffer.isInvalid(),
                    "wrong-thread close did not preserve the original buffer");
            System.out.println("HOSTPERF REJECTED_CLOSE " + LABELS[checkpoint]);
        }
        require(glGetInteger(GL_CURRENT_PROGRAM) == 0 && glGetInteger(GL_VERTEX_ARRAY_BINDING) == 0
                && !glIsEnabled(GL_RASTERIZER_DISCARD) && glGetQueryi(GL_VERTICES_SUBMITTED, GL_CURRENT_QUERY) == 0,
                "unexpected state at the vanilla Solid handoff");
        var eye = event.getCamera().getPosition();
        float x = (float) (last.getX() - eye.x), y = (float) (last.getY() - eye.y), z = (float) (last.getZ() - eye.z);
        // The stock loop resets ChunkOffset on the Java side, but doesn't upload that reset.
        verifyUniform(shader.getId(), "ChunkOffset", new float[]{x, y, z});
        int indices = ((SectionBufferAccessor) buffer).hostperf$indexCount();
        float[] color = RenderSystem.getShaderColor().clone();
        Matrix4f view = new Matrix4f(), projection = new Matrix4f();
        buffer.bind();
        require(glGetInteger(GL_VERTEX_ARRAY_BINDING) != 0 && glGetInteger(GL_ELEMENT_ARRAY_BUFFER_BINDING) != 0
                && glGetVertexAttribi(0, GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING) != 0, "lost native section backing");
        glEnable(GL_RASTERIZER_DISCARD);
        glBeginQuery(GL_VERTICES_SUBMITTED, query);
        try {
            for (float value : new float[]{0.25f, 0.75f}) {
                // Mutate the same caller matrices between draws. Never cache these on the VBO.
                view.translation(value, 1f - value, -value);
                projection.scaling(1f + value, value, 1f);
                RenderSystem.setShaderColor(value, 1f - value, 0.5f, 1f);
                buffer.drawWithShader(view, projection, shader);
                verifyUniform(shader.getId(), "ModelViewMat", view.get(new float[16]));
                verifyUniform(shader.getId(), "ProjMat", projection.get(new float[16]));
                verifyUniform(shader.getId(), "ColorModulator", new float[]{value, 1f - value, 0.5f, 1f});
            }
        } finally {
            glEndQuery(GL_VERTICES_SUBMITTED);
            glDisable(GL_RASTERIZER_DISCARD);
            VertexBuffer.unbind();
            RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            shader.setDefaultUniforms(VertexFormat.Mode.QUADS, event.getModelViewMatrix(), event.getProjectionMatrix(), game.getWindow());
            shader.CHUNK_OFFSET.set(x, y, z);
            shader.apply();
            shader.clear();
            shader.CHUNK_OFFSET.set(0f, 0f, 0f);
        }
        long submitted = glGetQueryObjectui64(query, GL_QUERY_RESULT);
        require(submitted == 2L * indices, "external VBO draw count mismatch");
        shared.append(LABELS[checkpoint]).append(',').append(key).append(',').append(indices)
                .append(',').append(submitted).append(",7\n");
    }

    private static void verifyUniform(int program, String name, float[] expected) {
        int location = glGetUniformLocation(program, name);
        require(location >= 0, "missing linked uniform: " + name);
        // Largest single float uniform is mat4. LWJGL 3.3.3's glGetnUniformfv
        // array overload forwards an element count for GL's byte-size parameter.
        float[] actual = new float[16];
        glGetUniformfv(program, location, actual);
        require(Arrays.equals(expected, 0, expected.length, actual, 0, expected.length),
                name + " expected " + Arrays.toString(expected) + ", got " + Arrays.toString(actual));
    }

    private void bindSentinels() {
        if (markerBuffers[0] == 0) {
            offset = glGetInteger(GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT);
            glCreateBuffers(markerBuffers);
            glNamedBufferStorage(markerBuffers[0], 32, 0);
            glNamedBufferStorage(markerBuffers[1], 32, 0);
            for (int i = 2; i < markerBuffers.length; i++) glNamedBufferStorage(markerBuffers[i], offset + 64L, 0);
        }
        oldIndirect = glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        oldStorage = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        for (int i = 0; i < SSBO_SLOTS; i++) {
            oldIndexed[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
            oldStart[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i);
            oldSize[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i);
            glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, markerBuffers[2 + i], offset, 64);
        }
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, markerBuffers[0]);
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, markerBuffers[1]);
    }

    private void checkAndRestoreBindings() {
        boolean restored = glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING) == markerBuffers[0]
                && glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING) == markerBuffers[1];
        for (int i = 0; i < SSBO_SLOTS; i++) {
            restored &= glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i) == markerBuffers[2 + i]
                    && glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i) == offset
                    && glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i) == 64;
            if (oldIndexed[i] == 0 || oldSize[i] == 0) glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, oldIndexed[i]);
            else glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, oldIndexed[i], oldStart[i], oldSize[i]);
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, oldStorage);
        glBindBuffer(GL_DRAW_INDIRECT_BUFFER, oldIndirect);
        require(restored, "terrain layer leaked third-party indirect or SSBO bindings");
    }

    private static void writePixels(String name, byte[] pixels) throws IOException {
        if (Boolean.getBoolean("hostperf.compact")) {
            try (var stream = new java.util.zip.GZIPOutputStream(Files.newOutputStream(Path.of(name + ".gz")))) {
                stream.write(pixels);
            }
        } else {
            Files.write(Path.of(name), pixels);
        }
    }

    private void capture(int color, int depth, int width, int height, String suffix) {
        require(glGetInteger(GL_PIXEL_PACK_BUFFER_BINDING) == 0, "unexpected pixel pack buffer");
        int bytes = Math.multiplyExact(Math.multiplyExact(width, height), Integer.BYTES);
        var data = MemoryUtil.memAlloc(bytes);
        try {
            var copy = new byte[bytes];
            glGetTextureImage(color, 0, GL_RGBA, GL_UNSIGNED_BYTE, data);
            data.get(0, copy);
            writePixels(LABELS[checkpoint] + suffix + ".rgba", copy);
            if (depth != 0) {
                glGetTextureImage(depth, 0, GL_DEPTH_COMPONENT, GL_UNSIGNED_INT, data);
                data.get(0, copy);
                writePixels(LABELS[checkpoint] + suffix + ".depth", copy);
            }
        } catch (IOException problem) {
            throw new UncheckedIOException(problem);
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    private static String targetName(Minecraft game, int draw) {
        if (draw == game.getMainRenderTarget().frameBufferId) return "main";
        var translucent = game.levelRenderer.getTranslucentTarget();
        if (translucent != null && draw == translucent.frameBufferId) return "translucent";
        var particle = game.levelRenderer.getParticlesTarget();
        if (particle != null && draw == particle.frameBufferId) return "particles";
        return draw == 0 ? "default" : "offscreen";
    }

    private void log(String event, String target) {
        var main = Minecraft.getInstance().getMainRenderTarget();
        trace.append(LABELS[checkpoint]).append(',').append(event).append(',').append(target).append(',')
                .append(main.width).append(',').append(main.height).append('\n');
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }
}
