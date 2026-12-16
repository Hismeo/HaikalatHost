package com.haikalat.host.renderer.terrain;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Stable identity attached to one logical terrain VBO. The original GL name remains vanilla's. */
public final class TerrainGeometry {
    /** Implemented by the frontend. Both operations run on the GL owner, with byte offsets. */
    public interface VertexBinding {
        void bind(int arenaBuffer, long byteOffset);
        void materialize(int arenaBuffer, long byteOffset, int byteLength);
    }

    static final int MAX_VERTICES = 262_144;
    static final int STRIDE = 32;
    private final boolean captureBounds, sorted, captureFaces;
    private final TerrainLayer layer;

    private long revision, indexRevision;
    private int prospectiveVertices;
    private boolean prospectiveResort, external;
    private int source, indexSource;
    private int vertices;
    private Bounds bounds;
    TerrainRanges.Slot slot, indexSlot;
    QuadFaces faces;
    int indexMask;

    public TerrainGeometry(boolean captureBounds, boolean sorted) {
        this(captureBounds, sorted, false);
    }

    public TerrainGeometry(boolean captureBounds, boolean sorted, boolean captureFaces) {
        this(captureBounds, sorted, captureFaces, false);
    }

    public TerrainGeometry(boolean captureBounds, boolean sorted, boolean captureFaces, boolean solid) {
        this(captureBounds, sorted ? TerrainLayer.TRANSLUCENT : solid ? TerrainLayer.SOLID : TerrainLayer.CUTOUT, captureFaces);
    }

    public TerrainGeometry(boolean captureBounds, TerrainLayer layer, boolean captureFaces) {
        this.layer = layer;
        this.sorted = layer.sorted();
        this.captureBounds = captureBounds && !sorted;
        this.captureFaces = captureFaces && !sorted;
    }

    public void beginUpload(MeshData mesh) {
        // An exception or an unsupported mesh may leave the previous VAO in use.
        // Revoke cached draws now, but keep its backing until the VAO actually changes.
        revoke();
        if (external || mesh == null || mesh.getClass() != MeshData.class) return;
        MeshData.DrawState draw = mesh.drawState();
        int count = draw.vertexCount();
        if (draw.format() != DefaultVertexFormat.BLOCK || draw.mode() != VertexFormat.Mode.QUADS
                || count <= 0 || count > MAX_VERTICES || (count & 3) != 0
                || draw.indexCount() != count / 4 * 6) return;
        ByteBuffer data = mesh.vertexBuffer();
        if (data.order() != ByteOrder.nativeOrder() || data.remaining() != count * STRIDE) return;
        if (sorted) {
            // Keep the original 32-bit index path for exceptional, very large sections.
            if (draw.indexType() != VertexFormat.IndexType.SHORT || !validIndices(mesh.indexBuffer(), count)) return;
        } else if (mesh.indexBuffer() != null) return;
        prospectiveVertices = count;
        if (captureFaces && count >= 256 && draw.format().getOffset(VertexFormatElement.POSITION) == 0)
            faces = QuadFaces.read(data, count);
        if (captureBounds) {
            bounds = Bounds.read(data, count, draw.format().getOffset(VertexFormatElement.POSITION));
        }
    }

    boolean acceptsDirect(ByteBuffer data) {
        return !sorted && !external && prospectiveVertices > 0 && data.isDirect()
                && data.remaining() == prospectiveVertices * STRIDE;
    }

    /** The old range is still authoritative during allocation and upload of the replacement. */
    void bind(TerrainRanges.Slot replacement, int arenaBuffer, VertexBinding binding) {
        if (external || sorted) throw new IllegalStateException("Cannot bind external or sorted geometry");
        replacement.bind(this, arenaBuffer, binding);
        if (slot != null) slot.retire();
        slot = replacement;
    }

    /** Called after vanilla has successfully replaced the original storage and restored its VAO. */
    public void uploadedDedicated() {
        if (slot != null) slot.retire();
    }

    public boolean virtual() {
        return slot != null && slot.virtual();
    }

    public void finishUpload(int source, int indexSource) {
        if (source > 0 && prospectiveVertices != 0 && (sorted ? indexSource > 0 : indexSource == 0)
                && (slot == null || slot.revision() == revision)) {
            // Retain the name, never expose it as a source until a pressure migration has restored its data.
            this.source = source;
            this.indexSource = indexSource;
            vertices = prospectiveVertices;
        } else {
            if (virtual()) slot.materialize();
            bounds = null;
            faces = null;
        }
        prospectiveVertices = 0;
    }

    /** Vanilla re-sorting updates only the EBO. The resident vertex revision remains valid. */
    public void beginResort(ByteBuffer indices) {
        if (!sorted) {
            invalidate();
            return;
        }
        invalidateIndices();
        prospectiveResort = validIndices(indices, vertices);
    }

    public void finishResort(int indexSource) {
        if (prospectiveResort && indexSource > 0) this.indexSource = indexSource;
        prospectiveResort = false;
    }

    // A relative index must not be allowed to escape the shared vertex range.
    static boolean validIndices(ByteBuffer indices, int count) {
        if (indices == null || indices.order() != ByteOrder.nativeOrder() || count <= 0 || count > 65536 || (count & 3) != 0
                || indices.remaining() != count / 4 * 6 * Short.BYTES) return false;
        for (int at = indices.position(); at < indices.limit(); at += Short.BYTES) {
            if (Short.toUnsignedInt(indices.getShort(at)) >= count) return false;
        }
        return true;
    }

    private void invalidateIndices() {
        if (indexSlot != null) indexSlot.retire();
        indexRevision++;
        indexSource = 0;
        prospectiveResort = false;
    }

    private void revoke() {
        invalidateIndices();
        if (virtual()) slot.forgetDraws();
        else if (slot != null) slot.retire();
        revision++;
        source = vertices = prospectiveVertices = 0;
        bounds = null;
        faces = null;
    }

    /** A repurposed section may still have a readable vanilla VBO. Keep its only store
     * until replacement, close, explicit access or pressure actually requires migration. */
    public void resetSection() {
        revoke();
        if (virtual()) slot.markReset();
    }

    /** An independent opaque EBO or world teardown can leave the VBO drawable. */
    public void invalidate() {
        revoke();
        if (virtual()) slot.materialize();
    }

    /** A native name can be retained and mutated indefinitely by an external caller. */
    public void expose() {
        invalidate();
        external = true;
    }

    /** Vanilla deletes its own objects. No private copy is needed on this path. */
    public void close() {
        revoke();
        uploadedDedicated();
        external = true;
    }

    long revision() { return revision; }
    long indexRevision() { return indexRevision; }
    public TerrainLayer layer() { return layer; }
    boolean solid() { return layer == TerrainLayer.SOLID; }
    boolean sorted() { return sorted; }
    int source() { return virtual() ? 0 : source; }
    int indexSource() { return indexSource; }
    int vertices() { return vertices; }
    int indexCount() { return vertices / 4 * 6; }
    Bounds bounds() { return bounds; }

    /** Read the real positions so resource packs and modded models may overhang their section. */
    record Bounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        static Bounds read(ByteBuffer vertices, int count, int positionOffset) {
            float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
            float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            int from = vertices.position() + positionOffset;
            int end = from + count * STRIDE;
            for (int pos = from; pos < end; pos += STRIDE) {
                float x = vertices.getFloat(pos);
                float y = vertices.getFloat(pos + Float.BYTES);
                float z = vertices.getFloat(pos + 2 * Float.BYTES);
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
                minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
                maxZ = Math.max(maxZ, z);
            }
            if (!Float.isFinite(minX) || !Float.isFinite(minY) || !Float.isFinite(minZ)
                    || !Float.isFinite(maxX) || !Float.isFinite(maxY) || !Float.isFinite(maxZ)) return null;
            return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }
}
