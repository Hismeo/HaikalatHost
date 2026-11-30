package com.haikalat.check;

import com.haikalat.host.client.TerrainMultiDraw;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL30C;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Exercises ordinary client ownership changes rather than creating test-only replacement GL targets. */
final class LifecycleCheck {
    private static final String SECOND_WORLD = "Render lifecycle check";
    private enum Step { START, RESIZE, RELOAD, NETHER, OVERWORLD, DISCONNECT, SECOND_WORLD, DONE }
    private final long deadline = System.nanoTime() + 240_000_000_000L;
    private Step step = Step.START;
    private int width, height;
    private Vec3 returnPosition;
    private CompletableFuture<Void> reload;
    private final boolean checkGeometry = Boolean.getBoolean("haikalathost.stageGeometryCheck");
    private TerrainObjects previousTerrain;
    private volatile RuntimeException travelFailure;

    void tick(Minecraft game) {
        if (step == Step.DONE) return;
        require(System.nanoTime() < deadline, "Lifecycle check timed out at " + step);
        if (travelFailure != null) throw new IllegalStateException("Dimension change failed", travelFailure);
        switch (step) {
            case START -> {
                if (!ready(game, Level.OVERWORLD)) return;
                if (checkGeometry && game.options.renderDistance().get() < 8) game.options.renderDistance().set(8);
                returnPosition = game.player.position();
                var window = game.getWindow();
                width = window.getWidth(); height = window.getHeight();
                step = Step.RESIZE;
                window.setWindowed(width > 700 ? 640 : 800, height > 500 ? 420 : 540);
            }
            case RESIZE -> {
                var window = game.getWindow();
                if (!ready(game, Level.OVERWORLD) || width == window.getWidth() && height == window.getHeight()) return;
                verifyTarget(game, "resized framebuffer " + width + "x" + height + " -> " + window.getWidth() + "x" + window.getHeight());
                step = Step.RELOAD;
                reload = game.reloadResourcePacks();
            }
            case RELOAD -> {
                if (reload == null || !reload.isDone()) return;
                reload.join();
                if (!ready(game, Level.OVERWORLD)) return;
                verifyTarget(game, "completed live resource reload");
                step = Step.NETHER;
                travel(game, Level.NETHER, new Vec3(0.5, 107, 0.5));
            }
            case NETHER -> {
                if (!ready(game, Level.NETHER)) return;
                verifyTarget(game, "rendered Nether after dimension change");
                step = Step.OVERWORLD;
                travel(game, Level.OVERWORLD, returnPosition);
            }
            case OVERWORLD -> {
                if (!ready(game, Level.OVERWORLD)) return;
                if (checkGeometry) {
                    // Wait for a rendered world which has genuinely allocated terrain replicas/commands.
                    if (!game.levelRenderer.hasRenderedAllSections()) return;
                    previousTerrain = terrainObjects();
                    if (!previousTerrain.allocated()) return;
                }
                verifyTarget(game, "rendered Overworld after returning from Nether");
                step = Step.DISCONNECT;
                // Match PauseScreen: close the level connection before waiting for its server.
                game.level.disconnect();
                game.disconnect(new TitleScreen());
            }
            case DISCONNECT -> {
                if (game.getSingleplayerServer() != null || game.level != null || !(game.screen instanceof TitleScreen)) return;
                if (previousTerrain != null) verifyTerrainRelease(previousTerrain);
                step = Step.SECOND_WORLD;
                var flows = game.createWorldOpenFlows();
                if (game.getLevelSource().levelExists(SECOND_WORLD)) {
                    flows.openWorld(SECOND_WORLD, () -> { throw new AssertionError("Could not open lifecycle check world"); });
                } else {
                    flows.createFreshLevel(SECOND_WORLD, new LevelSettings(SECOND_WORLD, GameType.CREATIVE, false,
                                    Difficulty.PEACEFUL, false, new GameRules(), WorldDataConfiguration.DEFAULT),
                            new WorldOptions(137L, false, false), WorldPresets::createNormalWorldDimensions, game.screen);
                }
            }
            case SECOND_WORLD -> {
                if (!ready(game, Level.OVERWORLD)) return;
                var server = game.getSingleplayerServer();
                require(server != null && SECOND_WORLD.equals(server.getWorldData().getLevelName()), "Did not open the second world");
                if (checkGeometry && (!game.levelRenderer.hasRenderedAllSections() || !terrainObjects().allocated())) return;
                verifyTarget(game, "rendered a second save in the same process");
                step = Step.DONE;
                LogUtils.getLogger().info("Render lifecycle check passed; stopping client normally");
                game.stop();
            }
        }
    }

    private record TerrainObjects(int array, int vertices, int indices, int[] indirect, int scratchBytes) {
        boolean allocated() {
            return array != 0 && vertices != 0 && scratchBytes > 0 && Arrays.stream(indirect).anyMatch(id -> id != 0);
        }
    }

    private static Object member(Object record, String name) throws ReflectiveOperationException {
        Method method = record.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(record);
    }

    private static TerrainObjects terrainObjects() {
        try {
            // Keep development-only ownership introspection off the public Host API.
            Method method = TerrainMultiDraw.class.getDeclaredMethod("ownedGeometry");
            method.setAccessible(true);
            Object record = method.invoke(null);
            return new TerrainObjects((int) member(record, "layout"), (int) member(record, "vertexArena"),
                    (int) member(record, "indexArena"), (int[]) member(record, "indirect"),
                    (int) member(record, "nativeScratchBytes"));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not inspect Host terrain ownership", error);
        }
    }

    private static void verifyTerrainRelease(TerrainObjects retired) {
        TerrainObjects active = terrainObjects();
        require(active.array == 0 && active.vertices == 0 && active.indices == 0 && active.scratchBytes == 0
                && Arrays.stream(active.indirect).allMatch(id -> id == 0), "Host retained a previous world's store or native scratch");
        require(!GL30C.glIsVertexArray(retired.array) && !GL15C.glIsBuffer(retired.vertices)
                && (retired.indices == 0 || !GL15C.glIsBuffer(retired.indices))
                && Arrays.stream(retired.indirect).noneMatch(id -> id != 0 && GL15C.glIsBuffer(id)),
                "The prior world's terrain GL names remained allocated after disconnect");
        require(GL11C.glGetError() == GL11C.GL_NO_ERROR, "GL error while releasing old terrain");
        LogUtils.getLogger().info("Render lifecycle: verified prior world's terrain store, indirect buffer and native scratch release before opening another save");
    }

    private static boolean ready(Minecraft game, ResourceKey<Level> dimension) {
        return game.level != null && game.level.dimension().equals(dimension) && game.player != null
                && game.player.tickCount >= 12 && game.screen == null && game.getOverlay() == null;
    }

    private void travel(Minecraft game, ResourceKey<Level> dimension, Vec3 pos) {
        var server = game.getSingleplayerServer();
        require(server != null, "Expected fixture's integrated server");
        var playerId = game.player.getUUID();
        server.execute(() -> {
            try {
                var player = server.getPlayerList().getPlayer(playerId);
                var target = server.getLevel(dimension);
                require(player != null && target != null, "Missing fixture player or dimension");
                require(player.teleportTo(target, pos.x, pos.y, pos.z, Set.of(), 0, 0), "Teleport rejected");
            } catch (RuntimeException error) { travelFailure = error; }
        });
    }

    private static void verifyTarget(Minecraft game, String context) {
        var target = game.getMainRenderTarget();
        var window = game.getWindow();
        require(target.width == window.getWidth() && target.height == window.getHeight(), "Main extent disagrees with framebuffer after " + context);
        require(GL30C.glIsFramebuffer(target.frameBufferId) && GL11C.glIsTexture(target.getColorTextureId())
                && GL11C.glIsTexture(target.getDepthTextureId()), "Stale framebuffer object after " + context);
        int error = GL11C.glGetError();
        require(error == GL11C.GL_NO_ERROR, "GL error 0x" + Integer.toHexString(error) + " after " + context);
        LogUtils.getLogger().info("Render lifecycle: {}", context);
    }

    private static void require(boolean condition, String issue) { if (!condition) throw new IllegalStateException(issue); }
}
