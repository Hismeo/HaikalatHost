package com.haikalat.check.aero;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Mod("aeroprobe")
public final class AeroProbe {
    private static final BlockPos HUB = new BlockPos(8, 201, 15);
    private static final String PROPELLER = "aeronautics:andesite_propeller";
    private final GraphicsStatus graphics = GraphicsStatus.valueOf(System.getProperty("aeroprobe.graphics", "FANCY"));
    private final long started = System.nanoTime();
    private final List<Map<String, Object>> samples = new ArrayList<>();
    private final String world = "Aeronautics probe " + UUID.randomUUID();
    private volatile boolean created, move;
    private volatile UUID assembledId;
    private volatile float serverRpm;
    private ServerSubLevel aircraft;
    private int serverTicks, frames, lastSampleTick = -100;
    private double initialX, initialY, initialZ, firstX, firstPixelX;
    private boolean finished;
    final Matrix4f legacyProjection = new Matrix4f(), legacyView = new Matrix4f();
    int worldFrames, hudFrames, worldFbo, hudFbo, depthAttachment, legacyFbo, legacyDepth;
    private final boolean host;

    public AeroProbe() {
        host = ModList.get().isLoaded("haikalathost");
        require(host == Boolean.getBoolean("aeroprobe.host"), "Unexpected Host mod selection");
        NeoForge.EVENT_BUS.addListener(this::clientTick);
        NeoForge.EVENT_BUS.addListener(this::serverTick);
        NeoForge.EVENT_BUS.addListener(this::legacy);
        NeoForge.EVENT_BUS.addListener(this::frame);
        if (host) HostDraw.install(this);
    }

    private void clientTick(ClientTickEvent.Post event) {
        var game = Minecraft.getInstance();
        if (finished) { game.stop(); return; }
        require(System.nanoTime() - started < 240_000_000_000L, "Timed out, see the last probe log and diagnostic.png");
        if (created || game.getOverlay() != null || !(game.screen instanceof TitleScreen
                || game.screen instanceof AccessibilityOnboardingScreen)) return;
        game.options.pauseOnLostFocus = false;
        game.options.renderDistance().set(5);
        game.options.simulationDistance().set(5);
        game.options.graphicsMode().set(graphics);
        // Keep desktop input out of the fixture while the real OpenGL context continues rendering.
        game.mouseHandler.releaseMouse();
        GLFW.glfwHideWindow(game.getWindow().getWindow());
        var rules = new GameRules();
        rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        created = true;
        game.createWorldOpenFlows().createFreshLevel(world, new LevelSettings(world, GameType.CREATIVE, false,
                Difficulty.PEACEFUL, false, rules, WorldDataConfiguration.DEFAULT), new WorldOptions(42, false, false),
                WorldPresets::createNormalWorldDimensions, game.screen);
    }

    private void serverTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (!created || !world.equals(server.getWorldData().getLevelName())
                || server.getPlayerList().getPlayers().isEmpty()) return;
        var level = server.overworld();
        var player = server.getPlayerList().getPlayers().getFirst();
        if (++serverTicks == 5) {
            level.setDayTime(6000);
            player.getAbilities().flying = true;
            player.onUpdateAbilities();
        }
        if (serverTicks >= 5 && (player.distanceToSqr(8.5, 200, 0.5) > 0.0025
                || Math.abs(player.getYRot()) > 0.1f || Math.abs(player.getXRot()) > 0.1f)) {
            player.connection.teleport(8.5, 200, 0.5, 0, 0);
            player.setDeltaMovement(0, 0, 0);
        }
        if (serverTicks == 35) {
            List<BlockPos> hull = new ArrayList<>();
            for (int x = -2; x <= 2; x++) {
                if (x == 0) continue;
                var color = x < 0 ? Blocks.MAGENTA_CONCRETE : Blocks.LIME_CONCRETE;
                put(level, hull, HUB.offset(x, 0, 0), color.defaultBlockState());
                // Inner wing blocks sit behind blue glass. The outer ones expose the same material.
                var glass = Math.abs(x) == 1 ? HUB.offset(x, 0, -1) : HUB.offset(x, 1, 0);
                put(level, hull, glass, Blocks.LIGHT_BLUE_STAINED_GLASS.defaultBlockState());
            }
            put(level, hull, HUB.south(), state("aeronautics:levitite"));
            put(level, hull, HUB, state("create:creative_motor").setValue(BlockStateProperties.FACING, Direction.NORTH));
            put(level, hull, HUB.north(), state(PROPELLER).setValue(BlockStateProperties.FACING, Direction.NORTH));
            aircraft = SubLevelAssemblyHelper.assembleBlocks(level, HUB, hull,
                    new BoundingBox3i(HUB.offset(-2, 0, -1), HUB.offset(2, 1, 1)));
            require(aircraft != null && hull.stream().allMatch(p -> level.getBlockState(p).isAir()), "Assembly left source blocks");
            var p = aircraft.logicalPose().position();
            initialX = p.x(); initialY = p.y(); initialZ = p.z();
            assembledId = aircraft.getUniqueId();
            LogUtils.getLogger().info("AEROPROBE assembled {} blocks around {} as {}", hull.size(), p, assembledId);
        }
        if (aircraft == null) return;
        var p = aircraft.logicalPose().position();
        var handle = RigidBodyHandle.of(aircraft);
        // Give the same two viewpoints to each renderer. Physics integrates the actual velocity.
        var targetVelocity = new Vector3d(initialX + (move ? 4 : 0) - p.x(), initialY - p.y(), initialZ - p.z()).mul(2);
        targetVelocity.y += 0.4;
        var rotation = aircraft.logicalPose().orientation();
        var angular = new Vector3d(rotation.x(), rotation.y(), rotation.z()).mul(-8 * Math.signum(rotation.w()));
        handle.addLinearAndAngularVelocity(targetVelocity.sub(handle.getLinearVelocity()), angular.sub(handle.getAngularVelocity()));
        serverRpm = propellerSpeed(level, aircraft.getPlot().getCenterBlock().north());
    }

    private static BlockState state(String id) {
        return BuiltInRegistries.BLOCK.getOptional(ResourceLocation.parse(id)).orElseThrow().defaultBlockState();
    }

    private static void put(ServerLevel level, List<BlockPos> hull, BlockPos p, BlockState state) {
        level.setBlockAndUpdate(p, state);
        hull.add(p);
    }

    private static float propellerSpeed(net.minecraft.world.level.Level level, BlockPos pos) {
        var entity = level.getBlockEntity(pos);
        return level.getBlockState(pos).is(state(PROPELLER).getBlock()) && entity instanceof KineticBlockEntity kinetic
                ? kinetic.getSpeed() : 0;
    }

    private void legacy(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            legacyProjection.set(event.getProjectionMatrix());
            legacyView.set(event.getModelViewMatrix());
            legacyFbo = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
            if (legacyFbo != 0) {
                legacyDepth = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER,
                        GL30C.GL_DEPTH_ATTACHMENT, GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            } else legacyDepth = 0;
        }
    }

    private void frame(RenderFrameEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (finished || mc.level == null || mc.player == null || assembledId == null || mc.screen != null) return;
        var container = SubLevelContainer.getContainer(mc.level);
        if (container == null || !(container.getSubLevel(assembledId) instanceof ClientSubLevel ship)) return;
        require(Minecraft.useShaderTransparency() == (graphics == GraphicsStatus.FABULOUS), "Unexpected transparency mode");
        var p = ship.renderPose().position();
        var rpm = propellerSpeed(mc.level, ship.getPlot().getCenterBlock().north());
        frames++;
        var tick = mc.player.tickCount;
        if (tick - lastSampleTick < 5) return;
        lastSampleTick = tick;
        var camera = mc.gameRenderer.getMainCamera();
        var eye = camera.getPosition();
        if (Math.abs(eye.x - 8.5) > 0.05 || Math.abs(eye.z - 0.5) > 0.05 || Math.abs(eye.y - 201.62) > 0.1
                || Math.abs(camera.getYRot()) > 0.1 || Math.abs(camera.getXRot()) > 0.1) return;
        try (var screenshot = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            var markers = markers(screenshot);
            var glass = sampleGlass(ship, eye, screenshot);
            if (frames == 1 || tick % 50 < 5) {
                LogUtils.getLogger().info("AEROPROBE tick={} craft={} rpm={}/{} pixels={} glass={} host world/HUD={}/{}",
                        tick, p, rpm, serverRpm, markers, glass, worldFrames, hudFrames);
                screenshot.writeToFile(Path.of("diagnostic.png"));
            }
            if (rpm != -16 || serverRpm != rpm || markers.magenta < 120 || markers.lime < 120 || !glass.transmitsBoth()) return;
            if (host && !(worldFrames > 0 && hudFrames > 0 && HostDraw.visible(screenshot, mc))) return;
            if (move && (p.x() - firstX < 3 || firstPixelX - markers.centerX() < 30)) return;
            var sample = new LinkedHashMap<String, Object>();
            sample.put("position", List.of(p.x(), p.y(), p.z()));
            sample.put("camera", List.of(eye.x, eye.y, eye.z, (double)camera.getYRot(), (double)camera.getXRot()));
            sample.put("clientTick", tick);
            sample.put("clientPropellerRpm", rpm);
            sample.put("serverPropellerRpm", serverRpm);
            sample.put("magentaPixels", markers.magenta);
            sample.put("limePixels", markers.lime);
            sample.put("hullScreenX", markers.centerX());
            sample.put("wingColors", glass);
            if (host) {
                sample.put("worldFrames", worldFrames); sample.put("hudFrames", hudFrames);
                sample.put("worldFbo", worldFbo); sample.put("worldDepthTexture", depthAttachment);
                sample.put("hudFbo", hudFbo);
                sample.put("worldAndHudMarkersVisible", true);
            }
            String filename = move ? "moving.png" : "assembled.png";
            screenshot.writeToFile(Path.of(filename));
            sample.put("screenshot", filename);
            samples.add(sample);
            if (!move) {
                firstX = p.x(); firstPixelX = markers.centerX(); move = true;
                return;
            }
            var result = new LinkedHashMap<String, Object>();
            result.put("status", "PASS");
            result.put("graphics", graphics.name()); result.put("host", host);
            result.put("subLevel", assembledId.toString()); result.put("renderer", ship.getRenderData().getClass().getName());
            result.put("gpu", GL11C.glGetString(GL11C.GL_RENDERER));
            result.put("dimensions", List.of(screenshot.getWidth(), screenshot.getHeight()));
            result.put("samples", samples);
            Files.writeString(Path.of("result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(result));
            LogUtils.getLogger().info("AEROPROBE PASS {} {} with {}", graphics, assembledId, result.get("renderer"));
            finished = true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private record Markers(int magenta, int lime, long sumX) {
        double centerX() { return (double)sumX / (magenta + lime); }
    }

    private static Markers markers(NativeImage image) {
        int width = image.getWidth(), height = image.getHeight(), magenta = 0, lime = 0;
        long sumX = 0;
        for (int y = height / 3; y < height * 2 / 3; y++) {
            for (int x = width / 6; x < width * 5 / 6; x++) {
                int abgr = image.getPixelRGBA(x, y);
                int r = abgr & 255, g = (abgr >>> 8) & 255, b = (abgr >>> 16) & 255;
                boolean pink = r > 60 && b > 45 && r > 2 * g && b > 2 * g;
                boolean green = g > 60 && g > r * 1.35 && g > 2 * b;
                if (pink) magenta++;
                else if (green) lime++;
                else continue;
                sumX += x;
            }
        }
        return new Markers(magenta, lime, sumX);
    }

    private record Rgb(int r, int g, int b) {}

    private record WingColors(Rgb barePink, Rgb glazedPink, Rgb glazedGreen, Rgb bareGreen) {
        boolean transmitsBoth() {
            return glazedPink.r > glazedGreen.r + 10 && glazedGreen.g > glazedPink.g + 20
                    && glazedPink.g > barePink.g + 6 && glazedGreen.b > bareGreen.b + 8;
        }
    }

    private WingColors sampleGlass(ClientSubLevel ship, Vec3 eye, NativeImage image) {
        var toClip = new Matrix4f(legacyProjection).mul(legacyView);
        var hub = ship.getPlot().getCenterBlock();
        var colors = new ArrayList<Rgb>(4);
        for (int offset : new int[]{-2, -1, 1, 2}) {
            // Sample the center of the concrete front face through any intervening glass.
            var point = new Vector3d(hub.getX() + offset + 0.5, hub.getY() + 0.5, hub.getZ());
            var relative = ship.renderPose().transformPosition(point).sub(eye.x, eye.y, eye.z);
            var clip = toClip.transformProject(new Vector3f((float) relative.x, (float) relative.y, (float) relative.z));
            int x = (int)((1 + clip.x) * image.getWidth() / 2), y = (int)((1 - clip.y) * image.getHeight() / 2);
            require(clip.isFinite() && x >= 0 && x < image.getWidth() && y >= 0 && y < image.getHeight(), "Wing outside camera");
            int pixel = image.getPixelRGBA(x, y);
            colors.add(new Rgb(pixel & 255, pixel >>> 8 & 255, pixel >>> 16 & 255));
        }
        return new WingColors(colors.get(0), colors.get(1), colors.get(2), colors.get(3));
    }

    static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
