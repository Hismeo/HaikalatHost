package com.haikalat.check;

import com.haikalat.host.client.ClientTerrainConfig;
import com.haikalat.host.client.HostRenderSupport;
import com.haikalat.host.client.TerrainVertexBufferAccess;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryStack;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;

final class TerrainUploadCheck {
    private TerrainUploadCheck() {}

    static void verify() {
        if (!HostRenderSupport.isEnabled()) return;
        int previousVao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        int previousVbo = GL11C.glGetInteger(GL15C.GL_ARRAY_BUFFER_BINDING);
        int foreignVao = GL45C.glCreateVertexArrays();
        int foreignEbo = GL45C.glCreateBuffers();
        GL45C.glVertexArrayElementBuffer(foreignVao, foreignEbo);
        try (var vertices = new ByteBufferBuilder(1024); var indices = new ByteBufferBuilder(128);
             var buffer = new VertexBuffer(VertexBuffer.Usage.STATIC)) {
            Method upload = dispatcher("lambda$uploadSectionLayer$5", MeshData.class);
            Method resort = dispatcher("lambda$uploadSectionIndexBuffer$6", ByteBufferBuilder.Result.class);
            var access = (TerrainVertexBufferAccess) buffer;
            access.haikalathost$markSectionBuffer();
            int vao = name(buffer, "arrayObjectId");
            int vbo = name(buffer, "vertexBufferId");
            int ebo = name(buffer, "indexBufferId");

            // First upload requires vanilla's actual attribute setup and shared index allocation.
            MeshData first = mesh(vertices, 0);
            require(!canSkipBind(access, first), "A layout-less section skipped its first bind");
            byte[] expected = bytes(first.vertexBuffer());
            upload.invoke(null, buffer, first);
            verifyBytes(vbo, expected);
            int shared = attached(vao);
            require(shared > 0 && shared != ebo, "Missing initial sequential indices");

            // Updating a stock layout, including a switch from shared to explicit indices, must not
            // configure whichever unrelated VAO happened to be current before the task.
            MeshData sorted = mesh(vertices, 5);
            MeshData.SortState sort = sorted.sortQuads(indices, VertexSorting.byDistance(0, 0, 0));
            require(canSkipBind(access, sorted) == ClientTerrainConfig.options().directUpload(), "Wrong section update route");
            expected = bytes(sorted.vertexBuffer());
            byte[] expectedIndices = bytes(sorted.indexBuffer());
            GL30C.glBindVertexArray(foreignVao);
            upload.invoke(null, buffer, sorted);
            verifyBytes(vbo, expected);
            verifyBytes(ebo, expectedIndices);
            require(attached(vao) == ebo, "Explicit index buffer not attached to the section");
            verifyBoundary(foreignVao, foreignEbo);

            var reordered = sort.buildSortedIndexBuffer(indices, VertexSorting.byDistance(0, 0, 20));
            byte[] expectedResort = bytes(reordered.byteBuffer());
            require(!java.util.Arrays.equals(expectedIndices, expectedResort), "Resort did not exercise a different order");
            GL30C.glBindVertexArray(foreignVao);
            resort.invoke(null, buffer, reordered);
            verifyBytes(ebo, expectedResort);
            require(attached(vao) == ebo, "Index-only upload lost the section EBO");
            verifyBoundary(foreignVao, foreignEbo);

            GL30C.glBindVertexArray(foreignVao);
            upload.invoke(null, buffer, mesh(vertices, 10));
            require(attached(vao) == shared, "Transition from sorted back to sequential lost the shared EBO");
            verifyBoundary(foreignVao, foreignEbo);
            LogUtils.getLogger().info("Terrain upload check passed: first setup, direct bytes, resort, shared index transition and foreign VAO");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not exercise the section upload runnables", failure);
        } finally {
            GL30C.glBindVertexArray(previousVao);
            GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, previousVbo);
            BufferUploader.invalidate();
            GL30C.glDeleteVertexArrays(foreignVao);
            GL15C.glDeleteBuffers(foreignEbo);
        }
    }

    private static boolean canSkipBind(TerrainVertexBufferAccess access, MeshData mesh) {
        int previous = access.haikalathost$enterSectionUpload(mesh);
        try {
            return access.haikalathost$directSectionUpload();
        } finally {
            access.haikalathost$leaveSectionUpload(previous);
        }
    }

    private static MeshData mesh(ByteBufferBuilder storage, float x) {
        var builder = new BufferBuilder(storage, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK);
        for (int z : new int[]{1, 6}) {
            for (int vertex = 0; vertex < 4; vertex++) {
                int u = vertex == 1 || vertex == 2 ? 1 : 0;
                int v = vertex >= 2 ? 1 : 0;
                builder.addVertex(x + u, v, z).setColor(-1).setUv(u, v).setLight(0x00F000F0).setNormal(0, 0, 1);
            }
        }
        return builder.buildOrThrow();
    }

    private static Method dispatcher(String name, Class<?> data) throws ReflectiveOperationException {
        Method method = SectionRenderDispatcher.class.getDeclaredMethod(name, VertexBuffer.class, data);
        method.setAccessible(true);
        return method;
    }

    private static int name(VertexBuffer buffer, String field) throws ReflectiveOperationException {
        var handle = VertexBuffer.class.getDeclaredField(field);
        handle.setAccessible(true);
        return handle.getInt(buffer);
    }

    private static int attached(int vao) { return GL45C.glGetVertexArrayi(vao, GL15C.GL_ELEMENT_ARRAY_BUFFER_BINDING); }

    private static byte[] bytes(ByteBuffer data) {
        byte[] result = new byte[data.remaining()];
        data.duplicate().get(result);
        return result;
    }

    private static void verifyBytes(int buffer, byte[] expected) {
        try (var stack = MemoryStack.stackPush()) {
            var actual = stack.malloc(expected.length);
            GL45C.glGetNamedBufferSubData(buffer, 0L, actual);
            for (int i = 0; i < expected.length; i++) {
                require(actual.get(i) == expected[i], "Section buffer bytes differ after upload");
            }
        }
    }

    private static void verifyBoundary(int foreignVao, int foreignEbo) {
        require(GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING) == 0, "Upload changed original post-task VAO state");
        require(attached(foreignVao) == foreignEbo, "Upload touched an unrelated VAO's element buffer");
        require(GL11C.glGetError() == GL11C.GL_NO_ERROR, "GL error during section upload");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
