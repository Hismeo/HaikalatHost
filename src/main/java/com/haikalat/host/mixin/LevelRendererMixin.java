package com.haikalat.host.mixin;

import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.renderer.terrain.WorldTerrain;
import com.haikalat.host.renderer.world.WorldRenderer;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin implements ClientRenderRuntime.Access, WorldTerrain {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private ObjectArrayList<RenderSection> visibleSections;
    @Shadow private double xTransparentOld, yTransparentOld, zTransparentOld;
    @Unique private final ClientRenderRuntime haikalatHost$runtime = new ClientRenderRuntime();
    @Unique private WorldRenderer haikalatHost$worldRenderer;

    @Override public ClientRenderRuntime haikalatHost$runtime() { return haikalatHost$runtime; }
    @Override public ObjectArrayList<RenderSection> haikalatHost$visibleSections() { return visibleSections; }
    @Override public double haikalatHost$oldX() { return xTransparentOld; }
    @Override public double haikalatHost$oldY() { return yTransparentOld; }
    @Override public double haikalatHost$oldZ() { return zTransparentOld; }
    @Override public void haikalatHost$setOld(double x, double y, double z) {
        xTransparentOld = x;
        yTransparentOld = y;
        zTransparentOld = z;
    }

    @WrapMethod(method = "renderLevel")
    private void haikalatHost$view(DeltaTracker time, boolean outline, Camera camera, GameRenderer game,
                                   LightTexture light, Matrix4f view, Matrix4f projection, Operation<Void> original) {
        haikalatHost$runtime.renderView(minecraft, camera, view, projection,
                () -> original.call(time, outline, camera, game, light, view, projection),
                () -> {
                    if (haikalatHost$worldRenderer == null)
                        haikalatHost$worldRenderer = new WorldRenderer(minecraft, (LevelRenderer) (Object) this, haikalatHost$runtime);
                    haikalatHost$worldRenderer.render(time, outline, camera, game, light, view, projection);
                });
    }

    @WrapMethod(method = "setLevel")
    private void haikalatHost$world(ClientLevel level, Operation<Void> original) {
        haikalatHost$releaseWorld();
        haikalatHost$runtime.changeWorld(level, () -> original.call(level));
    }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void haikalatHost$reload(CallbackInfo ci) { haikalatHost$runtime.reload(); }

    @Inject(method = "close", at = @At("HEAD"))
    private void haikalatHost$close(CallbackInfo ci) {
        haikalatHost$releaseWorld();
        haikalatHost$runtime.close();
    }

    @Unique
    private void haikalatHost$releaseWorld() {
        if (haikalatHost$worldRenderer != null) haikalatHost$worldRenderer.close();
        haikalatHost$worldRenderer = null;
    }
}
