package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.minecraft.scene.Environment;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

/** Reusable value storage. Native callback arguments never enter this page. */
final class WorldPage {
    final Matrix4f view = new Matrix4f();
    final Matrix4f projection = new Matrix4f();
    final Quaternionf rotation = new Quaternionf();
    final Environment.Colors colors = new Environment.Colors();

    void camera(Matrix4fc view, Matrix4fc projection, Quaternionfc rotation) {
        this.view.set(view);
        this.projection.set(projection);
        this.rotation.set(rotation);
    }
}
