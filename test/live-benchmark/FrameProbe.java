package com.haikalat.check.performance;

import com.mojang.blaze3d.systems.RenderSystem;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ChargedProjectiles;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.lwjgl.opengl.GL46C.*;

/** Never installed in timed runs. Read actual RGB before the platform swaps the back buffer. */
public final class FrameProbe {
    private static final boolean HOST = Boolean.getBoolean("hostperf.expectFrame");
    private static final boolean CONFLICT = Boolean.getBoolean("hostperf.competingFrame");
    private static FrameProbe active;
    private static boolean sawLoading;
    private static int foreign;

    private enum Case {
        PLAY, ITEMS, SWAP_ITEMS, CROSSBOW, PANORAMA, CANCEL_HAND, CANCEL_LAYER, CANCEL_HUD, HIDE_AFTER_LEVEL,
        POST_EFFECT, SCREEN, OVERLAY, SKIP
    }

    private final Minecraft game;
    private final Thread thread = Thread.currentThread();
    private final List<String> order = new ArrayList<>();
    private final List<String> report = new ArrayList<>();
    private final List<RenderLevelStageEvent.Stage> stages = new ArrayList<>();
    private final List<String> layers = new ArrayList<>();
    private final int[] viewport = new int[4];
    private Case step;
    private int foreignBefore;
    private String pending;
    private int posted;
    private List<String> reference;

    public static void foreignFrame() { foreign++; }

    static void loading() {
        if (sawLoading) return;
        var client = Minecraft.getInstance();
        if (client != null && client.level == null) {
            System.out.println("HOSTPERF verified loading frame " + checkOwnership());
            sawLoading = true;
        }
    }

    static String checkOwnership() {
        boolean owned = StackWalker.getInstance().walk(stack -> stack.anyMatch(f ->
                f.getClassName().equals("com.haikalat.host.renderer.frame.FrameLayout")
                        && f.getMethodName().equals("render")));
        if (owned != HOST || CONFLICT && foreign == 0) {
            throw new IllegalStateException("Wrong frame owner expectedHost=" + HOST
                    + " actualHost=" + owned + " foreign=" + foreign);
        }
        return owned ? "host" : "native";
    }

    FrameProbe(Minecraft game) {
        this.game = game;
        require(sawLoading, "no client frame without a world");
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::pre);
        bus.addListener(this::stage);
        bus.addListener(this::hand);
        bus.addListener(this::hud);
        bus.addListener(this::layer);
        bus.addListener(this::afterLayer);
        bus.addListener(this::afterHud);
        bus.addListener(this::screenPre);
        bus.addListener(this::screenPost);
        bus.addListener(this::post);
        active = this;
        game.gameMode.setLocalMode(GameType.SURVIVAL);
        // The fixture station is above the ground. Switching out of flight would allow
        // a different number of gravity ticks during the blocking PNG readbacks.
        game.player.getAbilities().mayfly = true;
        game.player.getAbilities().flying = true;
        game.player.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        start(Case.PLAY);
    }

    private void start(Case next) {
        step = next;
        order.clear();
        stages.clear();
        layers.clear();
        posted = 0;
        pending = null;
        foreignBefore = foreign;
        game.options.hideGui = false;
        if (step == Case.SCREEN) game.setScreen(new Screen(Component.literal("frame verification")) {
            @Override public boolean isPauseScreen() { return false; }
            @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
                mark("screen");
                graphics.fill(0, 0, 24, 24, 0xff21d257);
            }
        });
        if (step == Case.OVERLAY) game.setOverlay(new Overlay() {
            @Override public boolean isPauseScreen() { return false; }
            @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
                mark("overlay");
                graphics.fill(0, 0, 24, 24, 0xffd25121);
            }
        });
        if (step == Case.SKIP) {
            game.setOverlay(null);
            game.setScreen(null);
            game.noRender = true;
        }
    }

    private void require(boolean condition, String detail) {
        if (!condition) throw new IllegalStateException("frame " + step + " " + detail + " order=" + order);
    }

    private void mark(String name) {
        if (active != this) return;
        require(Thread.currentThread() == thread && RenderSystem.isOnRenderThread(), "wrong render thread");
        order.add(name);
    }

    private void bound() {
        var main = game.getMainRenderTarget();
        glGetIntegerv(GL_VIEWPORT, viewport);
        require(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == main.frameBufferId
                && viewport[0] == 0 && viewport[1] == 0
                && viewport[2] == main.viewWidth && viewport[3] == main.viewHeight,
                "render target or viewport leaked");
    }

    private void disturb() {
        if (!HOST) return;
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
        glViewport(1, 2, 3, 4);
        RenderSystem.setProjectionMatrix(new Matrix4f().zero(), RenderSystem.getVertexSorting());
    }

    private void pre(RenderFrameEvent.Pre event) {
        if (active != this) return;
        checkOwnership();
        // The HUD lerps this value on every client tick. Use the same nonzero vignette on both sides.
        game.gui.vignetteBrightness = 0.375f;
        mark("pre");
    }

    private void stage(RenderLevelStageEvent event) {
        if (active != this) return;
        stages.add(event.getStage());
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            mark("world");
            bound();
            if (step == Case.HIDE_AFTER_LEVEL) game.options.hideGui = true;
            if (step == Case.PANORAMA) game.gameRenderer.setPanoramicMode(true);
            if (step == Case.ITEMS || step == Case.SWAP_ITEMS) {
                equip(new ItemStack(Items.DIAMOND), new ItemStack(Items.GOLD_INGOT));
            }
            if (step == Case.CROSSBOW) {
                var crossbow = new ItemStack(Items.CROSSBOW);
                crossbow.set(DataComponents.CHARGED_PROJECTILES, ChargedProjectiles.of(new ItemStack(Items.ARROW)));
                equip(crossbow, new ItemStack(Items.GOLD_INGOT));
            }
            if (step == Case.POST_EFFECT) {
                game.gameRenderer.loadEffect(ResourceLocation.withDefaultNamespace("shaders/post/blur.json"));
                require(game.gameRenderer.currentEffect() != null, "missing blur chain");
                game.gameRenderer.currentEffect().setUniform("Radius", 4f);
                // Allocating the chain unbinds its temporary targets.
                game.getMainRenderTarget().bindWrite(true);
                disturb();
            }
        }
    }

    private void equip(ItemStack main, ItemStack off) {
        game.player.setItemInHand(InteractionHand.MAIN_HAND, main);
        game.player.setItemInHand(InteractionHand.OFF_HAND, off);
        for (int i = 0; i < 8; i++) game.gameRenderer.itemInHandRenderer.tick();
    }

    private void hand(RenderHandEvent event) {
        if (active != this) return;
        bound();
        boolean main = event.getHand() == InteractionHand.MAIN_HAND;
        if (step == Case.ITEMS) {
            require(event.getItemStack().is(main ? Items.DIAMOND : Items.GOLD_INGOT), "stale held item");
        }
        if (step == Case.SWAP_ITEMS) {
            require(event.getItemStack().is(main ? Items.DIAMOND : Items.IRON_INGOT), "stale hand after listener");
            if (main) equip(new ItemStack(Items.EMERALD), new ItemStack(Items.IRON_INGOT));
        }
        mark(main ? "main" : "off");
        if (step == Case.CANCEL_HAND && main) {
            event.setCanceled(true);
            disturb();
        }
    }

    private void hud(RenderGuiEvent.Pre event) {
        if (active != this) return;
        mark("hud");
        bound();
        if (step == Case.CANCEL_HUD) event.setCanceled(true);
    }

    private void layer(RenderGuiLayerEvent.Pre event) {
        if (active != this) return;
        bound();
        require(pending == null, "missing layer post");
        layers.add(event.getName().toString());
        if (step == Case.CANCEL_LAYER && layers.size() == 1) {
            event.setCanceled(true);
            disturb();
        } else pending = event.getName().toString();
    }

    private void afterLayer(RenderGuiLayerEvent.Post event) {
        if (active != this) return;
        require(event.getName().toString().equals(pending), "wrong or cancelled layer post");
        pending = null;
        posted++;
    }

    private void afterHud(RenderGuiEvent.Post event) { mark("afterHud"); }
    private void screenPre(ScreenEvent.Render.Pre event) { mark("beforeScreen"); }
    private void screenPost(ScreenEvent.Render.Post event) { mark("afterScreen"); }
    private void post(RenderFrameEvent.Post event) {
        if (active != this) return;
        mark("post");
        if (step == Case.ITEMS || step == Case.SWAP_ITEMS || step == Case.CROSSBOW) equip(ItemStack.EMPTY, ItemStack.EMPTY);
        if (step == Case.PANORAMA) game.gameRenderer.setPanoramicMode(false);
        if (step == Case.POST_EFFECT) game.gameRenderer.shutdownEffect();
    }

    public static void readback() {
        if (active == null) return;
        active.mark("swap");
        checkOwnership();
        active.readRgb();
    }

    private void readRgb() {
        var main = game.getMainRenderTarget();
        var camera = game.gameRenderer.getMainCamera();
        System.out.println("HOSTPERF FRAME " + step + " eye=" + camera.getPosition() + " yaw=" + camera.getYRot()
                +" pitch=" + camera.getXRot() + " partial=" + camera.getPartialTickTime());
        int w = main.viewWidth, h = main.viewHeight;
        int[] source = new int[w * h], back = new int[w * h];
        int read = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, main.frameBufferId);
            glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, source);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
            glReadBuffer(GL_BACK);
            glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, back);
        } finally { glBindFramebuffer(GL_READ_FRAMEBUFFER, read); }
        require(glGetError() == GL_NO_ERROR, "GL error before swap");
        int different = 0;
        for (int i = 0; i<source.length; i++) if (((source[i]^back[i])&0xffffff) != 0) different++;
        require(different == 0, "main/back RGB mismatches " + different);
        if (step == Case.SCREEN || step == Case.OVERLAY) {
            int rgb = Integer.reverseBytes(back[(h - 4) * w + 4]) >>> 8;
            require(rgb == (step == Case.SCREEN ? 0x21d257 : 0xd25121), "lost screen marker " + Integer.toHexString(rgb));
        }
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y<h; y++) for (int x = 0; x<w; x++)
            image.setRGB(x, h - y - 1, Integer.reverseBytes(back[y * w + x]) >>> 8);
        try { ImageIO.write(image, "png", Path.of("frame-" + step.name().toLowerCase(Locale.ROOT) + ".png").toFile()); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    boolean swapped() throws IOException {
        checkOwnership();
        var expected = new ArrayList<String>();
        if (step != Case.SKIP) {
            expected.addAll(List.of("pre", "world"));
            if (step == Case.CROSSBOW) expected.add("main");
            else if (step != Case.HIDE_AFTER_LEVEL && step != Case.PANORAMA) expected.addAll(List.of("main", "off"));
            expected.add("hud");
            if (step != Case.CANCEL_HUD) expected.add("afterHud");
            if (step == Case.SCREEN) expected.addAll(List.of("beforeScreen", "screen", "afterScreen"));
            if (step == Case.OVERLAY) expected.add("overlay");
            expected.add("post");
        }
        expected.add("swap");
        require(order.equals(expected), "expected " + expected);
        require(stages.equals(step == Case.SKIP ? List.of() : SemanticsProbe.STAGES), "world callbacks " + stages);
        if (step == Case.PLAY) {
            require(!layers.isEmpty(), "no layers");
            reference = List.copyOf(layers);
        }
        require(layers.equals(step == Case.CANCEL_HUD || step == Case.SKIP ? List.of() : reference), "wrong layer order");
        require(pending == null && posted == layers.size() - (step == Case.CANCEL_LAYER ? 1 : 0), "layer callback count");
        if (CONFLICT) require(foreign - foreignBefore == (step == Case.SKIP ? 0 : 1), "foreign hook was skipped or repeated");
        report.add(step + " " + String.join(" ", order) + " stages=" + stages.size() + " layers=" + layers.size() + " posted=" + posted);
        if (step == Case.SKIP) {
            active = null;
            game.noRender = false;
            Files.write(Path.of("frame-order.txt"), report);
            Files.writeString(Path.of("frame-owner.txt"), checkOwnership() + "\n");
            System.out.println("HOSTPERF verified client frame " + checkOwnership() + " x " + report.size());
            return true;
        }
        start(Case.values()[step.ordinal() + 1]);
        return false;
    }
}
