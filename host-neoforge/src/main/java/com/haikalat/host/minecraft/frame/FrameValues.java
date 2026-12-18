package com.haikalat.host.minecraft.frame;

import com.haikalat.host.minecraft.access.FrameClient;
import com.haikalat.host.minecraft.access.GameAccess;
import com.haikalat.host.minecraft.access.HandAccess;
import com.haikalat.host.minecraft.lifecycle.WorldRuntime;
import com.haikalat.host.minecraft.lifecycle.WorldSource;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Overlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.util.profiling.ProfileResults;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.gui.GuiLayerManager.NamedLayer;

import java.util.List;

/** Native bindings shared by the collector and drawer on the client thread. */
final class FrameValues {
    final Minecraft client;
    final FrameClient timing;
    final GameRenderer renderer;
    final GameAccess gameAccess;
    final HandAccess handAccess;
    final WorldRuntime world;
    final Camera camera;
    final DeltaTracker delta;

    // Borrowed for this frame only. Clear them even when an external callback fails.
    LocalPlayer player;
    Vec3 eye;
    Frustum frustum;
    PoseStack pose;
    ItemStack item;
    PostChain effect;
    ShaderInstance blitShader;
    List<NamedLayer> layers;
    Overlay overlay;
    Screen screen;
    ProfileResults profile;

    FrameValues(Minecraft client) {
        this.client = client;
        timing = (FrameClient) client;
        renderer = client.gameRenderer;
        gameAccess = (GameAccess) renderer;
        handAccess = (HandAccess) renderer.itemInHandRenderer;
        world = ((WorldSource) client.levelRenderer).host$world();
        camera = renderer.getMainCamera();
        delta = client.getTimer();
    }

    void clear() {
        player = null;
        eye = null;
        frustum = null;
        pose = null;
        item = null;
        effect = null;
        blitShader = null;
        layers = null;
        overlay = null;
        screen = null;
        profile = null;
    }
}
