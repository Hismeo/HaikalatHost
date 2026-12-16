package com.haikalat.host.runtime;

import com.haikalat.host.resource.BorrowedTarget;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Render-thread storage reused by one coordinator. Each admitted view owns it until finish. */
final class HostFrameContext {
    long id;
    long worldGeneration;
    long reloadGeneration;
    long pipelineGeneration;
    int windowWidth;
    int windowHeight;
    BorrowedTarget mainTarget;
    double cameraX, cameraY, cameraZ;
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();

    void capture(long id, long worldGeneration, long reloadGeneration, long pipelineGeneration,
                 int windowWidth, int windowHeight,
                 BorrowedTarget mainTarget, double cameraX, double cameraY, double cameraZ,
                 Matrix4fc view, Matrix4fc projection) {
        this.id = id;
        this.worldGeneration = worldGeneration;
        this.reloadGeneration = reloadGeneration;
        this.pipelineGeneration = pipelineGeneration;
        this.windowWidth = windowWidth;
        this.windowHeight = windowHeight;
        this.mainTarget = mainTarget;
        this.cameraX = cameraX;
        this.cameraY = cameraY;
        this.cameraZ = cameraZ;
        this.view.set(view);
        this.projection.set(projection);
    }

    Matrix4f copyView(Matrix4f dest) { return dest.set(view); }
    Matrix4f copyProjection(Matrix4f dest) { return dest.set(projection); }

    void release() {
        mainTarget = null;
        id = 0;
    }
}
