package com.haikalat.check.performance;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Properties;

/** Bounded samples of unmodified, sequential, opaque block uploads during stock travel. */
public final class FaceCapture {
    private final ByteBuffer data = ByteBuffer.allocate(24 << 20).putInt(0x48465131).putInt(0);
    private int meshes, quads;

    void upload(MeshData mesh) {
        if (meshes == 1024 || data.remaining() < 132 || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) return;
        var state = mesh.drawState();
        if (state.format() != DefaultVertexFormat.BLOCK || state.format().getVertexSize() != 32
                || state.mode() != VertexFormat.Mode.QUADS || mesh.indexBuffer() != null
                || state.vertexCount() <= 0 || state.vertexCount() > 65536 || state.vertexCount() % 4 != 0) return;
        var bytes = mesh.vertexBuffer().duplicate();
        if (bytes.remaining() != state.vertexCount() * 32 || bytes.remaining() + 4 > data.remaining()) return;
        data.putInt(state.vertexCount()).put(bytes);
        meshes++;
        quads += state.vertexCount() / 4;
    }

    void save(Properties info) throws IOException {
        if (meshes < 16 || quads < 1024) throw new IllegalStateException("Insufficient stock block uploads");
        data.putInt(4, meshes);
        try (var stream = new FileOutputStream("faces.bin")) {
            stream.write(data.array(), 0, data.position());
        }
        info.setProperty("traverse.face_meshes", Integer.toString(meshes));
        info.setProperty("traverse.face_quads", Integer.toString(quads));
    }
}
