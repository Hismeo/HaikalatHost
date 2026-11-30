package com.haikalat.check.compat;

import com.google.gson.*;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import net.minecraft.client.*;
import net.minecraft.client.gui.screens.*;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.*;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11C;

import java.io.*;
import java.nio.file.*;
import java.util.*;

@Mod("compatprobe")
public final class CompatProbe {
    static CompatProbe INSTANCE;
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String CASE = System.getProperty("compatprobe.case");
    private final boolean host = ModList.get().isLoaded("haikalathost");
    private final long started = System.nanoTime();
    private final String world = "Compatibility " + CASE + " " + UUID.randomUUID();
    private final JsonArray scenes;
    private final List<Map<String, Object>> results = new ArrayList<>();
    private final List<String> actions = Collections.synchronizedList(new ArrayList<>());
    private final List<String> errors = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Integer> renders = new LinkedHashMap<>();
    private final Map<String, Integer> framebufferSizes = new LinkedHashMap<>();
    private final List<long[]> timings = new ArrayList<>();
    private final List<Map<String, Object>> serverSamples = Collections.synchronizedList(new ArrayList<>());
    private volatile int scene = -1, sceneTick, run = -1, requestedRun = -1;
    private volatile boolean initialized, serverReady;
    private volatile Throwable failure;
    private boolean created;
    volatile boolean finished;
    private int appliedScene = -1, mode, frame, sceneFrames, particlesPeak;
    private long frameStart, lastFrame;
    private final Set<Integer> snapshots = new HashSet<>();
    private final Set<String> clientActions = new HashSet<>();
    private final Set<Integer> glErrors = new LinkedHashSet<>();
    final Matrix4f legacyProjection = new Matrix4f(), legacyView = new Matrix4f();
    int legacyFbo, legacyDepth, worldFrames, hudFrames;
    final Map<String,Integer> targetBindings = new LinkedHashMap<>();
    private static PlayerSkin skin;

    public CompatProbe() throws IOException {
        INSTANCE = this;
        require(host == Boolean.getBoolean("compatprobe.host"), "Unexpected Host selection");
        scenes = JsonParser.parseString(Files.readString(Path.of("scenario.json"))).getAsJsonObject().getAsJsonArray("scenes");
        NeoForge.EVENT_BUS.addListener(this::clientTick);
        NeoForge.EVENT_BUS.addListener(this::serverTick);
        NeoForge.EVENT_BUS.addListener(this::beforeFrame);
        NeoForge.EVENT_BUS.addListener(this::afterFrame);
        NeoForge.EVENT_BUS.addListener(this::legacy);
        if (host) HostProbe.install(this);
        if (Boolean.getBoolean("compatprobe.exerciseLateDrain")) {
            require(host && CASE.equals("baseline"), "The controlled late drain requires baseline-host");
            NeoForge.EVENT_BUS.addListener(this::lateHud);
        }
    }

    public static PlayerSkin skin() {
        if (skin != null) return skin;
        var image = new NativeImage(64, 64, true);
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) {
            int r = x < 32 ? 190 : 35, g = y < 32 ? 130 : 210, b = 160;
            boolean transparentOverlay = ((x + y) % 5 == 0) && (x >= 32 || y >= 32);
            image.setPixelRGBA(x, y, (transparentOverlay ? 0 : 255 << 24) | (b << 16) | (g << 8) | r);
        }
        var location = ResourceLocation.fromNamespaceAndPath("compatprobe", "skin");
        Minecraft.getInstance().getTextureManager().register(location, new DynamicTexture(image));
        skin = new PlayerSkin(location, "compatprobe", null, null, PlayerSkin.Model.WIDE, false);
        return skin;
    }

    public static void rendered(Entity entity) {
        var probe = INSTANCE;
        if (probe == null || probe.finished || probe.scene < 0) return;
        String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
        probe.renders.merge(type, 1, Integer::sum);
    }

    private JsonObject current() { return scenes.get(scene).getAsJsonObject(); }
    private String label() { return (mode == 0 ? "FANCY" : "FABULOUS") + "-" + current().get("id").getAsString(); }
    private int duration() { return current().has("ticks") ? current().get("ticks").getAsInt() : 260; }

    private void clientTick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (finished) return;
        try {
            if (failure != null) throw new IllegalStateException("Fixture failed", failure);
            require(System.nanoTime() - started < Long.getLong("compatprobe.timeoutSeconds",1200L) * 1_000_000_000L, "Client exceeded configured deadline");
            if (!created && mc.getOverlay() == null && (mc.screen instanceof TitleScreen || mc.screen instanceof AccessibilityOnboardingScreen)) {
                mc.options.pauseOnLostFocus = false;
                mc.options.graphicsMode().set(GraphicsStatus.FANCY);
                mc.mouseHandler.releaseMouse();
                GLFW.glfwShowWindow(mc.getWindow().getWindow());
                GLFW.glfwSetWindowTitle(mc.getWindow().getWindow(), "HaikalatHost compatibility - " + CASE);
                var rules = new GameRules();
                rules.getRule(GameRules.RULE_DAYLIGHT).set(false, null);
                rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
                rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
                rules.getRule(GameRules.RULE_MOBGRIEFING).set(false, null);
                created = true;
                mc.createWorldOpenFlows().createFreshLevel(world,
                        new LevelSettings(world, GameType.CREATIVE, false, Difficulty.NORMAL, true, rules, WorldDataConfiguration.DEFAULT),
                        new WorldOptions(42, true, false), WorldPresets::createNormalWorldDimensions, mc.screen);
            }
            if (mc.player == null || !serverReady) return;
            if (scene < 0) { requestedRun = 0; return; }
            if (requestedRun != run) return;
            if (appliedScene != run) {
                mc.setScreen(null);
                mc.options.keyUse.setDown(false);
                mc.options.setCameraType(CameraType.valueOf(current().has("camera") ? current().get("camera").getAsString() : "FIRST_PERSON"));
                var graphics = mode == 0 ? GraphicsStatus.FANCY : GraphicsStatus.FABULOUS;
                if (mc.options.graphicsMode().get() != graphics) {
                    mc.options.graphicsMode().set(graphics);
                    mc.levelRenderer.allChanged();
                }
                appliedScene = run;
                sceneFrames = 0; particlesPeak = 0; renders.clear(); framebufferSizes.clear(); targetBindings.clear(); snapshots.clear(); clientActions.clear();
                GLFW.glfwSetWindowTitle(mc.getWindow().getWindow(), "HaikalatHost compatibility - " + CASE + " - " + label());
                LogUtils.getLogger().info("COMPATPROBE scene {}", label());
            }
            if (current().has("client")) for (var element : current().getAsJsonArray("client")) {
                var action = element.getAsJsonObject();
                int at = action.get("at").getAsInt();
                if (sceneTick < at || !clientActions.add(action.toString())) continue;
                String op = action.get("op").getAsString();
                if (op.equals("inventory")) mc.setScreen(new InventoryScreen(mc.player));
                if (op.equals("close")) mc.player.closeContainer();
                if (op.equals("hook")) ContentHooks.client(mc, action.get("name").getAsString(), action);
            }
            mc.options.keyUse.setDown((current().has("use") && current().get("use").getAsBoolean() && sceneTick >= 40)
                    || (current().has("shoot") && sceneTick >= 60 && sceneTick < 210));
            ContentHooks.tickClient(mc, sceneTick, current());
        } catch (Throwable e) { fail(e); }
    }

    private void serverTick(ServerTickEvent.Post event) {
        var server = event.getServer();
        if (!created || !world.equals(server.getWorldData().getLevelName()) || server.getPlayerList().getPlayers().isEmpty() || finished) return;
        try {
            var p = server.getPlayerList().getPlayers().getFirst();
            var level = p.serverLevel();
            if (!initialized) {
                initialized = true;
                level.setDayTime(6000);
                command(p, "gamerule commandModificationBlockLimit 1048576");
                for (int x = -2; x <= 2; x++) for (int z = -2; z <= 2; z++) level.getChunk(x,z);
                command(p, "fill -32 199 -24 32 199 40 minecraft:smooth_stone");
                command(p, "fill -13 200 4 -7 203 4 minecraft:magenta_concrete");
                command(p, "fill 7 200 4 13 203 4 minecraft:lime_concrete");
                command(p, "fill -5 200 6 -2 203 6 minecraft:light_blue_stained_glass");
                command(p, "fill 2 200 6 5 203 6 minecraft:light_blue_stained_glass");
                p.connection.teleport(0.5, 200, -10.5, 0, 8);
                serverReady = true;
            }
            if (requestedRun != run && requestedRun >= 0) {
                run = requestedRun;
                scene = run % scenes.size();
                mode = run / scenes.size();
                sceneTick = 0;
                ContentHooks.reset(p);
                for (var dimension : server.getAllLevels()) {
                    var remove = new ArrayList<Entity>();
                    for (var entity : dimension.getAllEntities()) if (!(entity instanceof ServerPlayer)) remove.add(entity);
                    remove.forEach(Entity::discard);
                }
                p.closeContainer();
                p.removeAllEffects();
                p.setHealth(p.getMaxHealth());
                p.getFoodData().setFoodLevel(20);
                p.setGameMode(GameType.CREATIVE);
                p.getInventory().clearContent();
                p.stopUsingItem();
                p.getAbilities().flying = false;
                p.onUpdateAbilities();
                for (String tag : new ArrayList<>(p.getTags())) if (tag.startsWith("compat_")) p.removeTag(tag);
            }
            if (scene < 0) return;
            sceneTick++;
            if (current().has("actions")) for (var element : current().getAsJsonArray("actions")) {
                var action = element.getAsJsonObject();
                if (action.get("at").getAsInt() == sceneTick) act(p, action);
            }
            ContentHooks.tick(p, sceneTick, current());
            double y = current().has("y") ? current().get("y").getAsDouble() : 200;
            double z = current().has("z") ? current().get("z").getAsDouble() : -10.5;
            float pitch = current().has("pitch") ? current().get("pitch").getAsFloat() : 8;
            if (sceneTick % 10 == 0 && current().has("anchor") && current().get("anchor").getAsBoolean()) {
                var anchor = ContentHooks.anchor();
                p.connection.teleport(anchor == null ? 0.5 : anchor[0], anchor == null ? y : anchor[1], anchor == null ? z : anchor[2], anchor != null && anchor.length>3 ? (float)anchor[3] : 0, anchor != null && anchor.length>4 ? (float)anchor[4] : pitch);
                p.setDeltaMovement(Vec3.ZERO);
            }
            if (sceneTick % 20 == 0) sampleServer(p);
        } catch (Throwable e) { failure = e; }
    }

    static void command(ServerPlayer p, String command) throws Exception {
        CommandSourceStack source = p.createCommandSourceStack().withPermission(4).withSuppressedOutput();
        int result;
        try {
            result = p.server.getCommands().getDispatcher().execute(command, source);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            if (e.getRawMessage() instanceof net.minecraft.network.chat.Component message
                    && message.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents contents
                    && Set.of("commands.fill.failed", "commands.setblock.failed", "commands.fillbiome.failed").contains(contents.getKey())) {
                result = 0;
            } else throw e;
        }
        INSTANCE.actions.add(INSTANCE.scene + ":" + INSTANCE.sceneTick + " " + command + " => " + result);
    }

    private void act(ServerPlayer p, JsonObject a) throws Exception {
        String op = a.has("op") ? a.get("op").getAsString() : "command";
        switch (op) {
            case "command" -> command(p, a.get("command").getAsString());
            case "reset_overworld" -> {
                var overworld = p.server.overworld();
                if (p.serverLevel() != overworld) p.teleportTo(overworld, 0.5, 200, -10.5, 0, 8);
                else p.connection.teleport(0.5, 200, -10.5, 0, 8);
                // Returning from Starlight doesn't load the whole arena synchronously.
                for (int x = -3; x <= 2; x++) for (int z = -2; z <= 2; z++) overworld.getChunk(x, z);
                record("Combined arena reset prepared in the Overworld");
            }
            case "map" -> { p.setItemInHand(InteractionHand.MAIN_HAND, MapItem.create(p.level(), 0, 0, (byte) 0, true, false)); p.containerMenu.broadcastChanges(); }
            case "use" -> {
                var result = p.gameMode.useItem(p, p.level(), p.getMainHandItem(), InteractionHand.MAIN_HAND);
                actions.add(label() + " item use " + result);
            }
            case "interact" -> {
                var pos = new BlockPos(a.get("x").getAsInt(), a.get("y").getAsInt(), a.get("z").getAsInt());
                var hit = new BlockHitResult(pos.getCenter(), Direction.UP, pos, false);
                var result = p.gameMode.useItemOn(p, p.level(), p.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
                actions.add(label() + " interact " + pos + " " + result);
            }
            case "hurt" -> {
                String type = a.get("entity").getAsString();
                float fraction = a.has("fraction") ? a.get("fraction").getAsFloat() : 0.45f;
                for (var e : p.serverLevel().getAllEntities()) if (e instanceof LivingEntity mob && BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).toString().equals(type)) {
                    mob.setHealth(mob.getMaxHealth() * fraction);
                    mob.hurt(p.damageSources().playerAttack(p), 1);
                }
            }
            case "hook" -> ContentHooks.run(p, a.get("name").getAsString(), a);
            default -> throw new IllegalArgumentException("Unknown action " + op);
        }
    }

    private void sampleServer(ServerPlayer p) throws Exception {
        var counts = new TreeMap<String, Integer>();
        var entities = new ArrayList<Map<String,Object>>();
        for (var entity : p.serverLevel().getAllEntities()) {
            String type = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString();
            counts.merge(type, 1, Integer::sum);
            if (type.startsWith("minecraft:") && !entity.getTags().contains("compat_fixture")) continue;
            var data = new LinkedHashMap<String,Object>();
            data.put("type",type); data.put("uuid",entity.getUUID().toString()); data.put("ticks",entity.tickCount);
            data.put("position",List.of(entity.getX(),entity.getY(),entity.getZ()));
            if (entity instanceof LivingEntity living) data.put("health",living.getHealth());
            var tag = new CompoundTag(); entity.saveWithoutId(tag); data.put("nbt",tag.toString());
            entities.add(data);
        }
        var data = new LinkedHashMap<String,Object>();
        data.put("scene",label()); data.put("tick",sceneTick); data.put("counts",counts); data.put("entities",entities);
        data.put("dimension",p.level().dimension().location().toString()); data.put("usingItem",p.isUsingItem());
        data.put("heldItem",p.getMainHandItem().toString());
        data.put("content",ContentHooks.serverEvidence(p));
        serverSamples.add(data);
    }

    private void beforeFrame(RenderFrameEvent.Pre event) {
        if (finished) return;
        frameStart = System.nanoTime(); frame++;
        if (host) HostProbe.frame(frame, scene < 0 ? "startup" : label());
    }

    private void legacy(RenderLevelStageEvent event) {
        if (finished || event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        legacyProjection.set(event.getProjectionMatrix()); legacyView.set(event.getModelViewMatrix());
        legacyFbo = GL11C.glGetInteger(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        legacyDepth = org.lwjgl.opengl.GL30C.glGetFramebufferAttachmentParameteri(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER, org.lwjgl.opengl.GL30C.GL_DEPTH_ATTACHMENT, org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
    }

    private void lateHud(RenderGuiEvent.Post event) {
        if (finished || scene < 0 || Minecraft.getInstance().level == null) return;
        var graphics = event.getGuiGraphics();
        var pose = graphics.pose().last().pose();
        var vertices = graphics.bufferSource().getBuffer(net.minecraft.client.renderer.RenderType.gui());
        // Same winding and vertex color as GuiGraphics.fill, but leave the batch pending for Host.
        int color = 0xFFFF30F0;
        vertices.addVertex(pose, 24, 24, 0).setColor(color);
        vertices.addVertex(pose, 12, 24, 0).setColor(color);
        vertices.addVertex(pose, 12, 36, 0).setColor(color);
        vertices.addVertex(pose, 24, 36, 0).setColor(color);
    }

    private void afterFrame(RenderFrameEvent.Post event) {
        long now = System.nanoTime();
        var mc = Minecraft.getInstance();
        if (finished || mc.level == null || mc.player == null || scene < 0 || appliedScene != run || requestedRun != run) { lastFrame = now; return; }
        try {
            if (failure != null) throw new IllegalStateException("Server fixture failed", failure);
            int error;
            while ((error = GL11C.glGetError()) != GL11C.GL_NO_ERROR) glErrors.add(error);
            sceneFrames++;
            var mainTarget = mc.getMainRenderTarget();
            framebufferSizes.merge(mainTarget.width + "x" + mainTarget.height, 1, Integer::sum);
            int particles = Integer.parseInt(mc.particleEngine.countParticles());
            particlesPeak = Math.max(particlesPeak, particles);
            if (sceneTick >= 70 && sceneTick <= duration() - 10) timings.add(new long[]{mode,scene,frame,sceneTick,now-frameStart,lastFrame == 0 ? 0 : now-lastFrame,particles,mainTarget.width,mainTarget.height});
            lastFrame = now;
            int shot = sceneTick / 80;
            if (sceneTick >= 80 && snapshots.add(shot)) {
                try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                    image.writeToFile(Path.of(label()+"-"+shot+".png"));
                    if (sceneTick >= duration()-40) {
                        require(nonBlack(image) > image.getWidth()*image.getHeight()/5, "Mostly black frame");
                        if (host) HostProbe.requireVisible(image,mc);
                        if (Boolean.getBoolean("compatprobe.exerciseLateDrain")) {
                            double scale = mc.getWindow().getGuiScale();
                            int abgr = image.getPixelRGBA((int)(18 * scale), (int)(30 * scale));
                            require((abgr & 255) > 230 && ((abgr >>> 8) & 255) < 80
                                    && ((abgr >>> 16) & 255) > 215, "Late HUD batch not visible");
                        }
                    }
                }
            }
            if (sceneTick < duration()) return;
            require(glErrors.isEmpty(), "OpenGL errors " + glErrors);
            var result = new LinkedHashMap<String,Object>();
            result.put("scene",label()); result.put("ticks",sceneTick); result.put("frames",sceneFrames);
            result.put("renders",new LinkedHashMap<>(renders)); result.put("peakParticles",particlesPeak);
            result.put("framebufferSizes",new LinkedHashMap<>(framebufferSizes));
            result.put("worldHandoffs",worldFrames); result.put("hudHandoffs",hudFrames);
            result.put("modEvidence",ContentHooks.clientEvidence(mc));
            result.put("worldTargets",new LinkedHashMap<>(targetBindings));
            if (current().has("verify")) ContentHooks.verify(current().get("verify").getAsString());
            if (current().has("expectRendered")) for (var entity : current().getAsJsonArray("expectRendered")) {
                require(renders.getOrDefault(entity.getAsString(),0)>10,"Entity not rendered " + entity);
            }
            if (current().has("minParticles")) require(particlesPeak >= current().get("minParticles").getAsInt(), "Particles missing");
            results.add(result);
            if (host) HostProbe.write(Path.of("handoff.csv"));
            Files.writeString(Path.of("progress.json"),JSON.toJson(results));
            if (run + 1 < 2 * scenes.size()) requestedRun = run + 1;
            else finish("PASS",null);
            // Prevent another frame from finalizing the same scene while the server switches.
            appliedScene = -2;
        } catch (Throwable e) { fail(e); }
    }

    private static int nonBlack(NativeImage image) {
        int count = 0;
        for (int y=0;y<image.getHeight();y++) for(int x=0;x<image.getWidth();x++) {
            int v = image.getPixelRGBA(x,y);
            if ((v & 255)>8 || ((v >>> 8)&255)>8 || ((v >>> 16)&255)>8) count++;
        }
        return count;
    }

    void captureFailure(Throwable error) { if (failure == null) failure = error; }

    private void fail(Throwable e) {
        if (finished) return;
        LogUtils.getLogger().error("COMPATPROBE FAIL",e);
        try { finish("FAIL",e); } catch (Exception writeError) { throw new IllegalStateException(writeError); }
    }

    private void finish(String status, Throwable problem) throws IOException {
        finished = true;
        var mc = Minecraft.getInstance();
        if (problem != null) {
            var trace = new StringWriter(); problem.printStackTrace(new PrintWriter(trace)); errors.add(trace.toString());
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) { image.writeToFile(Path.of("failure.png")); }
        }
        if (host) HostProbe.write(Path.of("handoff.csv"));
        try (var out = Files.newBufferedWriter(Path.of("frames.csv"))) {
            out.write("graphics,scene,frame,scene_tick,render_cpu_ns,frame_interval_ns,particles,width,height\n");
            for (var t : timings) out.write((t[0]==0?"FANCY":"FABULOUS")+","+scenes.get((int)t[1]).getAsJsonObject().get("id").getAsString()+","+t[2]+","+t[3]+","+t[4]+","+t[5]+","+t[6]+","+t[7]+","+t[8]+"\n");
        }
        Files.writeString(Path.of("actions.log"),String.join("\n",actions));
        Files.writeString(Path.of("server-samples.json"),JSON.toJson(serverSamples));
        var result = new LinkedHashMap<String,Object>();
        result.put("status",status); result.put("case",CASE); result.put("host",host);
        result.put("scenes",results); result.put("errors",errors); result.put("glErrors",glErrors);
        result.put("gpu",GL11C.glGetString(GL11C.GL_RENDERER)); result.put("glVersion",GL11C.glGetString(GL11C.GL_VERSION));
        result.put("elapsedSeconds",(System.nanoTime()-started)/1e9);
        Files.writeString(Path.of("result.json.tmp"),JSON.toJson(result));
        Files.move(Path.of("result.json.tmp"), Path.of("result.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        mc.options.keyUse.setDown(false);
        if (ModList.get().isLoaded("tacz")) GunScenario.releaseInput(mc);
        if (Boolean.getBoolean("compatprobe.autoClose")) {
            LogUtils.getLogger().info("COMPATPROBE {} {} - evidence saved, stopping client", status, CASE);
            mc.stop();
            return;
        }
        mc.options.pauseOnLostFocus = true;
        mc.mouseHandler.releaseMouse();
        if (mc.player != null) mc.setScreen(new PauseScreen(true));
        GLFW.glfwShowWindow(mc.getWindow().getWindow());
        GLFW.glfwSetWindowTitle(mc.getWindow().getWindow(), "HaikalatHost compatibility - " + CASE + " - " + status + " - review");
        LogUtils.getLogger().info("COMPATPROBE {} {} - client retained for review",status,CASE);
    }

    static void record(String message) { INSTANCE.actions.add(message); }

    static void require(boolean check,String reason) { if (!check) throw new IllegalStateException(reason); }
}
