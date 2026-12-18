package com.haikalat.host.renderer.entity;

import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.api.input.EntityBatch.Row;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.scene.Frustum;

final class EntityVisibility {
    static boolean inRange(Row row, FrameInput frame) {
        if (row.range == EntityBatch.Range.EXTERNAL) return row.inRange;
        double size = row.size;
        double distance = switch (row.range) {
            case DEFAULT -> (Double.isNaN(size) ? 1 : size) * (64 * row.viewScale);
            case EXTENDED -> (Double.isNaN(size) ? 1 : size*10) * (64 * row.viewScale);
            case STAND -> (Double.isNaN(size) || size == 0 ? 4 : size*4) * 64;
            case THROWN -> (Double.isNaN(size) ? 4 : size*4) * 64;
            case EXTERNAL -> throw new AssertionError();
        };
        double x = row.x-frame.x(), y = row.y-frame.y(), z = row.z-frame.z();
        return x*x + y*y + z*z < distance*distance;
    }

    static boolean intersects(Row row, FrameInput frame, EntityBatch input, Frustum frustum) {
        if (!inRange(row,frame)) return false;
        if (row.noCull) return true;
        input.bounds(row);
        double x0=row.minX-.5, y0=row.minY-.5, z0=row.minZ-.5;
        double x1=row.maxX+.5, y1=row.maxY+.5, z1=row.maxZ+.5;
        double extent = x1-x0 + (y1-y0) + (z1-z0);
        if (Double.isNaN(extent) || extent==0) {
            x0=row.x-2; y0=row.y-2; z0=row.z-2;
            x1=row.x+2; y1=row.y+2; z1=row.z+2;
        }
        if (frustum.visible(x0,y0,z0,x1,y1,z1)) return true;
        return input.leashBounds(row) && frustum.visible(row.minX,row.minY,row.minZ,row.maxX,row.maxY,row.maxZ);
    }

    private EntityVisibility() {}
}
