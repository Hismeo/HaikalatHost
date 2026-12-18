package com.haikalat.host.renderer.blockentity;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.Kind;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.scene.Frustum;

/** Standard block renderers expose a fixed extent. The extension path supplies its
 * own distance test and bounds before the host performs the common frustum test. */
final class BlockVisibility {
    static boolean visible(State s, FrameInput frame, Frustum frustum) {
        double x=s.x, y=s.y, z=s.z;
        if (s.kind == Kind.EXTENSION) return s.unbounded || frustum.visible(
                x+s.minX,y+s.minY,z+s.minZ,x+s.maxX,y+s.maxY,z+s.maxZ);
        if (!inRange(s,frame)) return false;
        return switch (s.kind) {
            case CHEST -> frustum.visible(x-1,y,z-1,x+2,y+2,z+2);
            case SHULKER_BOX -> frustum.visible(x-.5,y-.5,z-.5,x+1.5,y+1.5,z+1.5);
            case SIGN -> frustum.visible(x,y,z,x+1,y+(s.standing ? 1.125 : 1),z+1);
            case BEACON -> frustum.visible(x,Math.min(y,1024),z,x+1,Math.max(y,1024),z+1);
            case ENCHANTING_TABLE, LECTERN, EMPTY -> frustum.visible(x,y,z,x+1,y+1.5,z+1);
            case DECORATED_POT -> frustum.visible(x,y,z,x+1,y+1.3,z+1);
            case SKULL -> s.skull.dragon ? frustum.visible(x-.75,y-.35,z-.75,x+1.75,y+1,z+1.75)
                    : frustum.visible(x,y,z,x+1,y+1,z+1);
            case CONDUIT -> frustum.visible(x,y-.25,z,x+1,y+1.25,z+1);
            case BANNER -> frustum.visible(x,s.standing ? y : y-1,z,x+1,s.standing ? y+2 : y+1,z+1);
            default -> frustum.visible(x,y,z,x+1,y+1,z+1);
        };
    }

    static boolean inRange(State s, FrameInput frame) {
        double dx=s.x+.5-frame.x(), dz=s.z+.5-frame.z();
        if (s.kind == Kind.BEACON) return dx*dx + dz*dz < 256*256;
        double dy=s.y+.5-frame.y();
        return dx*dx + dy*dy + dz*dz < 64*64;
    }

    private BlockVisibility() {}
}
