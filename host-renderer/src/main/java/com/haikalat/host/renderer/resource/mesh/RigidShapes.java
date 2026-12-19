package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.core.mesh.MeshData;

import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Generation-local CPU model cache. Uploads are deferred until a visible run is consumed. */
final class RigidShapes {
    static final int MAX_VERTICES = 1 << 19;
    private static final int MAX_SHAPES = 8192;
    record Shape(int id, int vertices) {}

    private final IdentityHashMap<Geometry, Shape> shapes = new IdentityHashMap<>();
    private final IdentityHashMap<Sprite, IdentityHashMap<Geometry, Shape>> atlasShapes = new IdentityHashMap<>();
    private final ArrayList<MeshData> pending = new ArrayList<>();
    private final java.util.BitSet atlasIds = new java.util.BitSet();
    private int cached, reserved;

    Shape resolve(Geometry geometry, Sprite atlas, Counters stats) {
        var cache = atlas == null ? shapes : atlasShapes.get(atlas);
        if (cache == null) {
            if (cached >= MAX_SHAPES) return null;
            atlasShapes.put(atlas, cache = new IdentityHashMap<>());
        }
        var known = cache.get(geometry);
        if (known != null || cache.containsKey(geometry) || cached >= MAX_SHAPES) return known;
        int vertices = geometry.data().length / Geometry.STRIDE * 4;
        var mesh = vertices > MAX_VERTICES - reserved ? null : RigidGeometry.bake(geometry, atlas);
        cached++;
        if (mesh == null) {
            cache.put(geometry, null);
            stats.modelFallbacks++;
            return null;
        }
        var shape = new Shape(pending.size(), vertices);
        if (atlas != null) atlasIds.set(shape.id());
        pending.add(mesh);
        cache.put(geometry, shape);
        reserved += vertices;
        return shape;
    }

    boolean atlas(int id) { return atlasIds.get(id); }
    MeshData pending(int id) { return pending.get(id); }
    void uploaded(int id) { pending.set(id, null); }
}
