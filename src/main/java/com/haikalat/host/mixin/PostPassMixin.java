package com.haikalat.host.mixin;

import com.haikalat.host.frontend.blaze3d.PostPassAccess;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.pipeline.post.PostPassRuntime;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.client.renderer.PostPass;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.IntSupplier;

@Mixin(PostPass.class)
abstract class PostPassMixin implements PostPassAccess {
    @Shadow @Final private List<IntSupplier> auxAssets;
    @Shadow @Final private List<String> auxNames;
    @Shadow @Final private EffectInstance effect;
    @Unique private PostPassRuntime haikalatHost$post;

    @Override
    public void haikalatHost$identify(List<String> auxiliarySamplers) {
        PostPass pass = (PostPass) (Object) this;
        if (auxiliarySamplers != null && pass.getClass() == PostPass.class) {
            haikalatHost$post = new PostPassRuntime(pass, auxiliarySamplers);
        } else if (HostOptions.DIAGNOSTICS) {
            LogUtils.getLogger().info("Haikalat post external {}: unknown program or pass", pass.getName());
        }
    }

    @Override
    public void haikalatHost$bindAuxiliary(String sampler, IntSupplier supplier, RenderTarget target, boolean depth) {
        if (haikalatHost$post != null) haikalatHost$post.addAuxiliary(sampler, supplier, target, depth);
    }

    @Inject(method = "process", at = @At("HEAD"))
    private void haikalatHost$beforePost(CallbackInfo callback) {
        if (RenderSystem.isOnRenderThread() && Minecraft.getInstance().levelRenderer instanceof ClientRenderRuntime.Access access) {
            access.haikalatHost$runtime().beforePostPass();
        }
    }

    @WrapOperation(method = "process", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/BufferUploader;draw(Lcom/mojang/blaze3d/vertex/MeshData;)V"))
    private void haikalatHost$submitQuad(MeshData mesh, Operation<Void> original) {
        var post = haikalatHost$post;
        if (post != null && RenderSystem.isOnRenderThread() && mesh.getClass() == MeshData.class
                && mesh.drawState().format() == DefaultVertexFormat.POSITION && mesh.drawState().vertexCount() == 4
                && mesh.drawState().mode() == VertexFormat.Mode.QUADS && mesh.drawState().indexCount() == 6
                && Minecraft.getInstance().levelRenderer instanceof ClientRenderRuntime.Access access) {
            boolean issued = access.haikalatHost$runtime().translatedPass(
                    () -> post.prepare(auxNames, auxAssets, effect),
                    () -> {
                        var quad = BufferUploaderInvoker.haikalatHost$upload(mesh);
                        post.draw(((VertexBufferIndexInvoker) quad).haikalatHost$indexType().asGLType);
                    });
            if (issued) return;
        }
        original.call(mesh);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void haikalatHost$close(CallbackInfo callback) {
        if (haikalatHost$post == null) return;
        haikalatHost$post.close();
        haikalatHost$post = null;
    }
}
