package com.haikalat.host.client;

import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.Objects;

/** An immutable projection and view, in the coordinate space chosen by the pass owner. */
public final class RenderView {
    private final Matrix4f projection;
    private final Matrix4f view;
    private final Vec3 origin;

    public RenderView(Matrix4fc projection, Matrix4fc view) {
        this(projection, view, Vec3.ZERO);
    }

    public RenderView(Matrix4fc projection, Matrix4fc view, Vec3 origin) {
        this.projection = new Matrix4f(projection);
        this.view = new Matrix4f(view);
        this.origin = Objects.requireNonNull(origin);
    }

    /** Subtract this origin in double precision when placing world-space geometry. */
    public Vec3 origin() { return origin; }

    public Matrix4f projection(Matrix4f destination) {
        return destination.set(projection);
    }

    public Matrix4f view(Matrix4f destination) {
        return destination.set(view);
    }

    void bind(CommandBuffer commands, ShaderProgram shader) {
        commands.setUniformMat4(shader, "ProjMat", projection);
        commands.setUniformMat4(shader, "ViewMat", view);
    }
}
