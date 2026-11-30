package com.haikalat.host.mixin.client;

import com.haikalat.host.client.ClientTerrainConfig;
import com.haikalat.host.client.CloudMeshCulling;
import com.haikalat.host.client.HostRenderSupport;
import com.haikalat.host.client.TerrainDrawBatch;
import com.haikalat.host.client.TerrainMeshAccess;
import com.haikalat.host.client.TerrainSourceStorage;
import com.haikalat.host.client.TerrainVertexBufferAccess;
import com.haikalat.host.client.TerrainMultiDraw;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.vertex.VertexArray;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL45C;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;

@Mixin(VertexBuffer.class)
abstract class VertexBufferMixin implements TerrainVertexBufferAccess {
    @Shadow @Final private VertexBuffer.Usage usage;
    @Shadow private int vertexBufferId;
    @Shadow private int indexBufferId;
    @Shadow private int arrayObjectId;
    @Shadow private VertexFormat format;
    @Shadow private VertexFormat.Mode mode;
    @Shadow private VertexFormat.IndexType indexType;
    @Shadow private int indexCount;
    @Shadow private RenderSystem.AutoStorageIndexBuffer sequentialIndices;
    @Shadow public abstract void bind();

    @Unique private GlBuffer haikalathost$vertices;
    @Unique private GlBuffer haikalathost$indices;
    @Unique private VertexArray haikalathost$vertexArray;
    @Unique private boolean haikalathost$trackedTerrain;
    @Unique private boolean haikalathost$sectionBuffer;
    @Unique private int haikalathost$sectionUpload;
    @Unique private static final int SECTION_UPLOAD_BOUND = 1;
    @Unique private static final int SECTION_UPLOAD_DIRECT = 2;

    @Override
    public void haikalathost$markSectionBuffer() {
        haikalathost$sectionBuffer = true;
    }

    @Override
    public int haikalathost$enterSectionUpload(@Nullable MeshData mesh) {
        int previous = haikalathost$sectionUpload;
        haikalathost$sectionUpload = 0;
        var options = ClientTerrainConfig.options();
        if (previous != 0 || !haikalathost$sectionBuffer || !HostRenderSupport.isEnabled()
                || (!options.directUpload() && !options.sourceReuse()) || !RenderSystem.isOnRenderThread()
                || usage != VertexBuffer.Usage.STATIC || vertexBufferId <= 0 || indexBufferId <= 0 || arrayObjectId <= 0
                || haikalathost$vertices == null || haikalathost$vertices.id() != vertexBufferId
                || haikalathost$indices == null || haikalathost$indices.id() != indexBufferId
                || haikalathost$vertexArray == null || haikalathost$vertexArray.id() != arrayObjectId) return previous;

        boolean established = format == DefaultVertexFormat.BLOCK && mode == VertexFormat.Mode.QUADS;
        if (mesh == null) {
            if (established) haikalathost$sectionUpload = options.directUpload() ? SECTION_UPLOAD_DIRECT : SECTION_UPLOAD_BOUND;
            return previous;
        }
        var state = mesh.drawState();
        if (state.format() != DefaultVertexFormat.BLOCK || state.mode() != VertexFormat.Mode.QUADS
                || state.indexCount() <= 0) return previous;

        // First upload or any layout change needs the ordinary setup. A shared-index growth also
        // needs Minecraft's legacy binding path; the necessary storage may not exist yet.
        boolean direct = options.directUpload() && established
                && (RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS).hasStorage(state.indexCount())
                    || mesh.indexBuffer() != null);
        haikalathost$sectionUpload = direct ? SECTION_UPLOAD_DIRECT : SECTION_UPLOAD_BOUND;
        return previous;
    }

    @Override
    public void haikalathost$leaveSectionUpload(int previous) {
        haikalathost$sectionUpload = previous;
    }

    @Override
    public boolean haikalathost$directSectionUpload() {
        return haikalathost$sectionUpload == SECTION_UPLOAD_DIRECT;
    }

    @Override
    public boolean haikalathost$recordTerrain(float x, float y, float z) {
        if (usage != VertexBuffer.Usage.STATIC || format != DefaultVertexFormat.BLOCK
                || mode != VertexFormat.Mode.QUADS || vertexBufferId <= 0 || indexCount <= 0) {
            return false;
        }
        RenderSystem.AutoStorageIndexBuffer sequential = sequentialIndices;
        if (sequential != null && sequential != RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS)) {
            return false;
        }
        int elements = sequential == null ? indexBufferId
                : ((AutoStorageIndexBufferAccessor) (Object) sequential).haikalathost$getBufferId();
        return TerrainDrawBatch.recordSection(vertexBufferId, elements, sequential != null, indexCount,
                (sequential == null ? indexType : sequential.type()).asGLType, x, y, z);
    }

    @Override
    public void haikalathost$forgetTerrain() {
        if (haikalathost$trackedTerrain) {
            TerrainMultiDraw.invalidate(vertexBufferId);
            TerrainMultiDraw.invalidateIndices(indexBufferId);
            TerrainSourceStorage.discardPayload(vertexBufferId);
            TerrainSourceStorage.discardPayload(indexBufferId);
            haikalathost$trackedTerrain = false;
        }
    }

    @WrapWithCondition(method = "_drawWithShader", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/ShaderInstance;apply()V"))
    private boolean haikalathost$shouldApplyCloudShader(ShaderInstance shader) {
        return CloudMeshCulling.shouldApplyShader(shader, CloudMeshCulling.isSuppressed((VertexBuffer) (Object) this));
    }

    @WrapWithCondition(method = "_drawWithShader", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;draw()V"))
    private boolean haikalathost$shouldDrawMesh(VertexBuffer buffer) {
        return !CloudMeshCulling.isSuppressed(buffer);
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;_glGenBuffers()I", ordinal = 0))
    private int haikalathost$allocateVertices(VertexBuffer.Usage usage) {
        if (!HostRenderSupport.isEnabled()) return GlStateManager._glGenBuffers();
        haikalathost$vertices = GlBuffer.arrayBuffer(haikalathost$usage(usage));
        return haikalathost$vertices.id();
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;_glGenBuffers()I", ordinal = 1))
    private int haikalathost$allocateIndices(VertexBuffer.Usage usage) {
        if (!HostRenderSupport.isEnabled()) return GlStateManager._glGenBuffers();
        haikalathost$indices = GlBuffer.elementArrayBuffer(haikalathost$usage(usage));
        return haikalathost$indices.id();
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;_glGenVertexArrays()I"))
    private int haikalathost$allocateLayout() {
        if (!HostRenderSupport.isEnabled()) return GlStateManager._glGenVertexArrays();
        haikalathost$vertexArray = new VertexArray();
        return haikalathost$vertexArray.id();
    }

    @WrapOperation(method = "uploadVertexBuffer", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;glBufferData(ILjava/nio/ByteBuffer;I)V"))
    private void haikalathost$uploadVertices(int target, ByteBuffer vertices, int bufferUsage, Operation<Void> original,
                                            @Local(argsOnly = true) MeshData.DrawState state) {
        if (!HostRenderSupport.isEnabled()) {
            original.call(target, vertices, bufferUsage);
            return;
        }
        TerrainMultiDraw.invalidate(vertexBufferId);
        boolean terrain = usage == VertexBuffer.Usage.STATIC && state.format() == DefaultVertexFormat.BLOCK
                && state.mode() == VertexFormat.Mode.QUADS;
        haikalathost$uploadSource(false, target, vertices, bufferUsage, original, terrain);
        if (terrain) {
            haikalathost$trackedTerrain = true;
            TerrainMultiDraw.rememberVertices(vertexBufferId, vertices, state.vertexCount(), state.indexCount());
        }
    }

    @Inject(method = "upload", at = @At("RETURN"))
    private void haikalathost$publishFaces(MeshData mesh, CallbackInfo ci) {
        var ranges = ((TerrainMeshAccess) mesh).haikalathost$faceRanges();
        if (ranges != null && sequentialIndices != null && vertexBufferId > 0) {
            TerrainMultiDraw.rememberFaces(vertexBufferId, ranges);
        }
    }

    @WrapOperation(method = {
            "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;)V",
            "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/MeshData$DrawState;Ljava/nio/ByteBuffer;)Lcom/mojang/blaze3d/systems/RenderSystem$AutoStorageIndexBuffer;"
    }, at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;glBufferData(ILjava/nio/ByteBuffer;I)V"), require = 2)
    private void haikalathost$uploadIndices(int target, ByteBuffer indices, int usage, Operation<Void> original) {
        if (!HostRenderSupport.isEnabled()) {
            original.call(target, indices, usage);
            return;
        }
        TerrainMultiDraw.invalidateIndices(indexBufferId);
        haikalathost$uploadSource(true, target, indices, usage, original, haikalathost$trackedTerrain);
    }

    @Unique
    private void haikalathost$uploadSource(boolean index, int target, ByteBuffer data, int usage,
                                           Operation<Void> original, boolean terrain) {
        int name = index ? indexBufferId : vertexBufferId;
        GlBuffer buffer = index ? haikalathost$indices : haikalathost$vertices;
        boolean reuse = terrain && haikalathost$sectionUpload != 0 && ClientTerrainConfig.options().sourceReuse()
                && buffer != null && buffer.id() == name && !buffer.isClosed();
        boolean profile = terrain && TerrainMultiDraw.profileUploads();
        int size = data.remaining();
        long start = profile ? System.nanoTime() : 0;
        if (!reuse || !TerrainSourceStorage.tryUpdate(buffer, data)) {
            TerrainSourceStorage.forget(name);
            if (index && haikalathost$directSectionUpload()) {
                // ELEMENT_ARRAY_BUFFER is VAO-local. Do not write into whichever VAO the caller left bound.
                GL45C.glNamedBufferData(name, data, usage);
            } else {
                // Keep the original ARRAY_BUFFER binding and the original upload hook for other paths.
                original.call(target, data, usage);
            }
            if (reuse) TerrainSourceStorage.allocated(name, size);
        }
        if (profile) TerrainMultiDraw.reportSourceUpload(index, size, System.nanoTime() - start);
    }

    @WrapOperation(method = {
            "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;)V",
            "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/MeshData$DrawState;Ljava/nio/ByteBuffer;)Lcom/mojang/blaze3d/systems/RenderSystem$AutoStorageIndexBuffer;"
    }, at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;_glBindBuffer(II)V"), require = 2)
    private void haikalathost$attachIndices(int target, int name, Operation<Void> original) {
        if (haikalathost$directSectionUpload()) GL45C.glVertexArrayElementBuffer(arrayObjectId, name);
        else original.call(target, name);
    }

    @WrapOperation(method = "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/MeshData$DrawState;Ljava/nio/ByteBuffer;)Lcom/mojang/blaze3d/systems/RenderSystem$AutoStorageIndexBuffer;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem$AutoStorageIndexBuffer;bind(I)V"))
    private void haikalathost$attachSharedIndices(RenderSystem.AutoStorageIndexBuffer buffer, int count,
                                                  Operation<Void> original) {
        if (haikalathost$directSectionUpload()) {
            int name = ((AutoStorageIndexBufferAccessor) (Object) buffer).haikalathost$getBufferId();
            if (name > 0 && buffer.hasStorage(count)) {
                GL45C.glVertexArrayElementBuffer(arrayObjectId, name);
                return;
            }
            // A producer that changed the upload after preflight must still grow on the right VAO.
            haikalathost$sectionUpload = SECTION_UPLOAD_BOUND;
            bind();
        }
        original.call(buffer, count);
    }

    @WrapWithCondition(method = "uploadVertexBuffer", at = {
            @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexFormat;clearBufferState()V"),
            @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexFormat;setupBufferState()V")
    }, require = 2)
    private boolean haikalathost$bindBeforeChangingFormat(VertexFormat layout) {
        if (haikalathost$directSectionUpload()) {
            haikalathost$sectionUpload = 0;
            bind();
        }
        return true;
    }

    @Redirect(method = "close", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;glDeleteBuffers(I)V", ordinal = 0))
    private void haikalathost$releaseVertices(int id) {
        if (HostRenderSupport.isEnabled()) {
            TerrainMultiDraw.invalidate(id);
            TerrainSourceStorage.forget(id);
        }
        if (haikalathost$vertices == null) RenderSystem.glDeleteBuffers(id);
        else haikalathost$vertices.close();
    }

    @Redirect(method = "close", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;glDeleteBuffers(I)V", ordinal = 1))
    private void haikalathost$releaseIndices(int id) {
        if (HostRenderSupport.isEnabled()) {
            TerrainMultiDraw.invalidateIndices(id);
            TerrainSourceStorage.forget(id);
        }
        if (haikalathost$indices == null) RenderSystem.glDeleteBuffers(id);
        else haikalathost$indices.close();
    }

    @Redirect(method = "close", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;glDeleteVertexArrays(I)V"))
    private void haikalathost$releaseLayout(int id) {
        if (haikalathost$vertexArray == null) RenderSystem.glDeleteVertexArrays(id);
        else haikalathost$vertexArray.close();
    }

    @Unique
    private static int haikalathost$usage(VertexBuffer.Usage usage) {
        return usage == VertexBuffer.Usage.STATIC ? GL15.GL_STATIC_DRAW : GL15.GL_DYNAMIC_DRAW;
    }
}
