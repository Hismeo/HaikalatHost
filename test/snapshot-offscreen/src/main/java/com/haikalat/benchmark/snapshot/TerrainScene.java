package com.haikalat.benchmark.snapshot;

import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.SectionBufferBuilder;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.fog.FogRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

final class TerrainScene implements AutoCloseable {
    private static final ChunkSectionLayer SOLID = ChunkSectionLayer.SOLID;
    private static final ChunkSectionLayer[] LAYERS = {SOLID};
    private static final RenderPassLayout LAYOUT = RenderPassLayout.simple("Off-screen terrain", GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
    private static final Supplier<String> PASS_LABEL = () -> "Off-screen terrain";
    private static final Optional<org.joml.Vector4fc> CLEAR_COLOR = Optional.of(new Vector4f(4 / 255f, 8 / 255f, 16 / 255f, 1));
    private static final OptionalDouble CLEAR_DEPTH = OptionalDouble.of(0.0);
    private static final int ATLAS_SIZE = 16;
    private static final int TEXEL_BYTES = 16;
    private static final int SECTION_EDGE = 16;
    private final List<AutoCloseable> resources = new ArrayList<>();

    private final TextureTarget target;
    private final ChunkSectionsToRender terrain;
    private final GpuTextureView atlas;
    private final GpuTextureView lightmap;
    private final GpuSampler sampler;
    private final GpuBuffer projection;
    private final GpuBuffer globals;
    private final GpuBufferSlice fog;

    TerrainScene(GpuDevice device, BenchmarkConfig config) {
        try {
            target = new TextureTarget("Benchmark color and depth", config.width(), config.height(),
                    GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
            resources.add(target::destroyBuffers);
            atlas = makeTexture(device, false);
            lightmap = makeTexture(device, true);
            sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            fog = own(new FogRenderer()).getBuffer(FogRenderer.FogMode.NONE);

            int columns = Math.min(config.sections(), 32);
            int rows = (config.sections() + columns - 1) / columns;
            Matrix4f matrix = new Matrix4f().scaling(2.0f / (columns * SECTION_EDGE), 2.0f / (rows * SECTION_EDGE), 1.0f)
                    .m30(-1.0f).m31(-1.0f).m32(device.getDeviceInfo().isZZeroToOne() ? 0.5f : 0.0f);
            try (var stack = MemoryStack.stackPush()) {
                projection = uniform(device, "Benchmark projection", Std140Builder.onStack(stack, 64).putMat4f(matrix).get());
                globals = uniform(device, "Benchmark globals", Std140Builder.onStack(stack, 48)
                        .putIVec3(0, 0, 0).putFloat(0).putVec3(0, 0, 0).putFloat(0)
                        .putVec2(config.width(), config.height()).putInt(0).putInt(0).get());
            }
            terrain = bake(device, config, columns);
        } catch (RuntimeException | Error error) {
            try {
                close();
            } catch (RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }

    void draw(CommandEncoder encoder) {
        try (RenderPass pass = encoder.createRenderPass(PASS_LABEL, LAYOUT, target.getColorTextureView(),
                CLEAR_COLOR, target.getDepthTextureView(), CLEAR_DEPTH)) {
            pass.setUniform("Globals", globals);
            pass.setUniform("Projection", projection);
            pass.setUniform("Fog", fog);
            terrain.renderLayers(LAYERS, sampler, pass, atlas, lightmap, null, false, null, false);
        }
    }

    GpuTexture color() {
        return target.getColorTexture();
    }

    GpuTexture depth() {
        return target.getDepthTexture();
    }

    private ChunkSectionsToRender bake(GpuDevice device, BenchmarkConfig config, int columns) {
        int side = config.quadsPerSide();
        int quads = config.quadsPerSection();
        int indexCount = quads * 6;
        int faceBytes = quads * SOLID.vertexBufferFaceSize();
        int meshBytes = faceBytes + SOLID.vertexBufferBakedFaceSize();
        int alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        int uniformSize = DynamicGpuData.CHUNK_SECTION_UBO_SIZE;
        int uniformStride = ((uniformSize + alignment - 1) / alignment) * alignment;
        ByteBuffer vertices = MemoryUtil.memAlloc(config.sections() * meshBytes);
        ByteBuffer uniforms = MemoryUtil.memCalloc(config.sections() * uniformStride);
        try (var bytes = new ByteBufferBuilder(meshBytes); var stack = MemoryStack.stackPush()) {
            BakedQuad quad = quad(14.0f / side - 0.25f);
            QuadInstance instance = new QuadInstance();
            instance.setBrightness((short) 255);
            instance.setLightCoords(0x00f000f0);
            for (int section = 0; section < config.sections(); section++) {
                var builder = new SectionBufferBuilder(bytes, PrimitiveTopology.QUADS, SOLID);
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < side; x++) {
                        int shade = 160 + ((section + x + y) & 3) * 24;
                        instance.setColor(0xff000000 | (shade << 16) | (shade << 8) | shade);
                        builder.addQuad(1 + x * 14.0f / side, 1 + y * 14.0f / side, 0, quad, instance);
                    }
                }
                try (var mesh = builder.build()) {
                    if (mesh == null || mesh.vertexBuffer().remaining() != meshBytes || mesh.drawState().indexCount() != indexCount) {
                        throw new IllegalStateException("Unexpected packed vanilla section mesh");
                    }
                    vertices.put(mesh.vertexBuffer());
                }
                int start = section * meshBytes;
                uniforms.position(section * uniformStride);
                new DynamicGpuData.ChunkSectionInfo(section % columns * SECTION_EDGE, section / columns * SECTION_EDGE,
                        0, 1, start / TEXEL_BYTES, (start + faceBytes) / TEXEL_BYTES).write(uniforms);
            }
            vertices.flip();
            uniforms.clear();
            GpuBuffer vertexBuffer = own(device.createBuffer(() -> "Baked terrain vertex data", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, vertices));
            GpuBuffer sectionUniforms = uniform(device, "Baked section offsets", uniforms);
            var offsets = new GpuBufferSlice[config.sections()];
            var draws = new ArrayList<RenderPass.Draw<GpuBufferSlice[]>>(config.sections());
            for (int section = 0; section < config.sections(); section++) {
                offsets[section] = sectionUniforms.slice((long) section * uniformStride, uniformSize);
                int drawIndex = section;
                draws.add(new RenderPass.Draw<>(0, indexCount, 0,
                        (slices, uploader) -> uploader.setUniform("ChunkSection", slices[drawIndex])));
            }
            ByteBuffer indices = stack.malloc(indexCount * Short.BYTES);
            for (int i = 0; i < quads; i++) {
                short base = (short) (i * 4);
                indices.putShort(base).putShort((short) (base + 1)).putShort((short) (base + 2));
                indices.putShort((short) (base + 2)).putShort((short) (base + 3)).putShort(base);
            }
            GpuBuffer indexBuffer = own(device.createBuffer(() -> "Quad indices", GpuBuffer.USAGE_INDEX, indices.flip()));
            var drawGroup = new ChunkSectionsToRender.DrawSeparateDrawGroup(vertexBuffer.slice(), indexBuffer.slice(),
                    IndexType.SHORT, List.copyOf(draws));
            GpuBuffer transform = uniform(device, "Terrain transform", new DynamicGpuData.TerrainTransform(
                    new Matrix4f(), ATLAS_SIZE, ATLAS_SIZE), stack);
            return new ChunkSectionsToRender.DrawSeparate(transform.slice(), Map.of(SOLID, List.of(drawGroup)), 0, offsets);
        } finally {
            MemoryUtil.memFree(uniforms);
            MemoryUtil.memFree(vertices);
        }
    }

    private static BakedQuad quad(float size) {
        var material = new BakedQuad.MaterialInfo(null, SOLID, null, null, null, -1, null, 0);
        return new BakedQuad(new Vector3f(0, 0, 0), new Vector3f(size, 0, 0), new Vector3f(size, size, 0), new Vector3f(0, size, 0),
                uv(0, 0), uv(1, 0), uv(1, 1), uv(0, 1), Direction.SOUTH, material);
    }

    private static long uv(float u, float v) {
        return Integer.toUnsignedLong(Float.floatToRawIntBits(u)) | ((long) Float.floatToRawIntBits(v) << 32);
    }

    private GpuTextureView makeTexture(GpuDevice device, boolean white) {
        String label = white ? "Synthetic lightmap" : "Synthetic checkerboard";
        GpuTexture texture = own(device.createTexture(label, GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM, ATLAS_SIZE, ATLAS_SIZE, 1, 1));
        try (var stack = MemoryStack.stackPush()) {
            ByteBuffer pixels = stack.malloc(ATLAS_SIZE * ATLAS_SIZE * 4);
            for (int y = 0; y < ATLAS_SIZE; y++) {
                for (int x = 0; x < ATLAS_SIZE; x++) {
                    int shade = white || ((x / 4 + y / 4) & 1) == 0 ? 255 : 96;
                    pixels.put((byte) shade).put((byte) shade).put((byte) shade).put((byte) 255);
                }
            }
            CommandEncoder encoder = device.createCommandEncoder();
            encoder.writeToTexture(texture, pixels.flip(), 0, 0, 0, 0, ATLAS_SIZE, ATLAS_SIZE);
            encoder.submit();
        }
        return own(device.createTextureView(texture));
    }

    private GpuBuffer uniform(GpuDevice device, String label, DynamicGpuData.TerrainTransform transform, MemoryStack stack) {
        ByteBuffer data = stack.calloc(DynamicGpuData.TERRAIN_TRANSFORM_UBO_SIZE);
        transform.write(data);
        data.clear();
        return uniform(device, label, data);
    }

    private GpuBuffer uniform(GpuDevice device, String label, ByteBuffer data) {
        return own(device.createBuffer(() -> label, GpuBuffer.USAGE_UNIFORM, data));
    }

    private <T extends AutoCloseable> T own(T resource) {
        resources.add(resource);
        return resource;
    }

    @Override
    public void close() {
        RuntimeException failure = null;
        for (AutoCloseable resource : resources.reversed()) {
            try {
                resource.close();
            } catch (Exception error) {
                if (failure == null) {
                    failure = new IllegalStateException("Could not close the terrain fixture", error);
                } else {
                    failure.addSuppressed(error);
                }
            }
        }
        resources.clear();
        if (failure != null) {
            throw failure;
        }
    }
}
