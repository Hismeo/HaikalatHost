package com.haikalat.host.mixin;

import com.haikalat.host.frontend.blaze3d.BlockVertexBinding;
import com.haikalat.host.frontend.blaze3d.TerrainBufferAccess;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.terrain.TerrainGeometry;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL45C.*;

/** Preserve vanilla's format setup, EBO selection, draw state, MeshData lifetime and GL ownership. */
@Mixin(VertexBuffer.class)
abstract class VirtualVertexBufferMixin implements TerrainBufferAccess.Virtual {
    @Shadow private int vertexBufferId;
    @Shadow private int arrayObjectId;
    @Shadow private VertexFormat format;
    @Unique private SectionRenderDispatcher haikalatHost$opaqueDispatcher;
    @Unique private BlockVertexBinding haikalatHost$binding;

    @Override
    public void haikalatHost$ownOpaque(SectionRenderDispatcher dispatcher) {
        haikalatHost$opaqueDispatcher = dispatcher;
    }

    @Inject(method = "close", at = @At("RETURN"))
    private void haikalatHost$dropOwner(CallbackInfo ci) {
        if (arrayObjectId != -1) return;
        // An external reference to a closed VBO must not keep its world alive.
        haikalatHost$opaqueDispatcher = null;
        haikalatHost$binding = null;
    }

    @WrapOperation(method = "uploadVertexBuffer", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/systems/RenderSystem;glBufferData(ILjava/nio/ByteBuffer;I)V"), require = 1, allow = 1)
    private void haikalatHost$uploadVertices(int target, ByteBuffer bytes, int usage, Operation<Void> original,
                                             @Local(argsOnly = true) MeshData.DrawState draw) {
        TerrainGeometry geometry = haikalatHost$opaqueDispatcher == null ? null
                : ((TerrainBufferAccess) this).haikalatHost$geometry();
        if (geometry != null && HostOptions.DIRECT_UPLOAD && target == GL_ARRAY_BUFFER && usage == GL_STATIC_DRAW
                && draw.format() == DefaultVertexFormat.BLOCK && BlockVertexBinding.supported()) {
            var renderer = Minecraft.getInstance().levelRenderer;
            if (renderer instanceof ClientRenderRuntime.Access access
                    && renderer.getSectionRenderDispatcher() == haikalatHost$opaqueDispatcher
                    && glGetInteger(GL_VERTEX_ARRAY_BINDING) == arrayObjectId
                    && glGetInteger(GL_ARRAY_BUFFER_BINDING) == vertexBufferId) {
                if (haikalatHost$binding == null)
                    haikalatHost$binding = new BlockVertexBinding(arrayObjectId, vertexBufferId, format != null);
                if (access.haikalatHost$runtime().tryDirectUpload(geometry, bytes, haikalatHost$binding)) return;
            }
        }
        original.call(target, bytes, usage);
        if (haikalatHost$binding != null) haikalatHost$binding.uploadedDedicated(geometry, draw.format());
    }
}
