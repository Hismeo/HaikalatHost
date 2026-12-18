package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.input.EntityBatch.Wings;

/** Resolve the two hinges once for both the opaque material and glint pass. */
public final class ElytraPose {
    private static final float FOLDED = (float)(Math.PI/12);

    public static void apply(Part left, Part right, Wings motion) {
        float pitch=FOLDED, yaw=0, roll=-FOLDED;
        float height=0;
        if (motion.flying) {
            double speed=Math.sqrt(motion.speedSquared);
            float spread=1;
            if (motion.vertical<0 && speed>=1e-4) spread-=(float)Math.pow(-motion.vertical/speed,1.5);
            pitch=spread*(float)(Math.PI/9) + (1-spread)*FOLDED;
            roll=spread*(float)(-Math.PI/2) - (1-spread)*FOLDED;
        } else if (motion.crouching) {
            height=3/16f;
            pitch=(float)(Math.PI*2/9);
            yaw=(float)(Math.PI/36);
            roll=(float)(-Math.PI/4);
        }
        if (motion.player) {
            pitch=motion.pitch+(pitch-motion.pitch)*.1f;
            yaw=motion.yaw+(yaw-motion.yaw)*.1f;
            roll=motion.roll+(roll-motion.roll)*.1f;
        }
        left.y=right.y=height;
        left.rx=right.rx=pitch;
        left.ry=yaw;
        right.ry=-yaw;
        left.rz=roll;
        right.rz=-roll;
    }

    private ElytraPose() {}
}
