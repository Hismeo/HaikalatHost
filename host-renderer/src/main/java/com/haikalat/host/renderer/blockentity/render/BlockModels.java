package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.scene.GameAngles;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

/** Atlas models with one common pose and, for a shulker box, an independently lifted lid. */
public final class BlockModels {
    private static final float HALF_PI=(float)(Math.PI/2);
    private static final Quaternionf[] FACINGS = java.util.Arrays.stream(Face.values())
            .map(BlockModels::rotation).toArray(Quaternionf[]::new);
    private final Quaternionf turn=new Quaternionf();
    private final Matrix4f pose=new Matrix4f(), lid=new Matrix4f();
    private final Matrix4f bodyLight=new Matrix4f(), lidLight=new Matrix4f();

    public void render(ModelDraw draw, State s, Matrix4fc base) {
        pose.set(base);
        boolean split = false;
        switch (s.kind) {
            case BED -> pose.translate(0,.5625f,0).rotate(turn.rotationX(HALF_PI))
                    .translate(.5f,.5f,.5f).rotate(turn.rotationZ((180+s.angle)*((float)Math.PI/180)))
                    .translate(-.5f,-.5f,-.5f);
            case BELL -> {
                if (s.swingTime>0 && s.facing!=null) {
                    var pivot=s.body;
                    float swing=GameAngles.sin(s.swingTime/(float)Math.PI)/(4+s.swingTime/3);
                    pose.translate(pivot.x,pivot.y,pivot.z).rotateZ(-s.facing.x*swing)
                            .rotateX(s.facing.z*swing).translate(-pivot.x,-pivot.y,-pivot.z);
                }
            }
            case SHULKER_BOX -> {
                pose.translate(.5f,.5f,.5f).scale(.9995f);
                orient(pose,s.facing);
                pose.scale(1,-1,-1).translate(0,-1,0);
                orient(bodyLight.set(base),s.facing);
                bodyLight.scale(1,-1,-1);
                turn.rotationZYX(0,270*s.open*(float)(Math.PI/180),0);
                lid.set(pose).translate(0,-s.open*.5f,0).rotate(turn);
                lidLight.set(bodyLight).rotate(turn);
                split=true;
            }
            default -> throw new IllegalArgumentException("Unexpected block model " + s.kind);
        }
        draw.atlas(s.material,s.light);
        if (split) {
            draw.drawAtlas(s.body,pose,bodyLight);
            draw.drawAtlas(s.lid,lid,lidLight);
        } else draw.draw(s.body,pose);
        if (s.damageTexture!=0) {
            draw.material(Slot.MAIN,Style.DAMAGE,s.damageTexture,s.light,-1);
            draw.draw(s.body,pose);
            if (split) draw.draw(s.lid,lid);
        }
    }

    static void orient(Matrix4f pose, Face facing) {
        if (facing!=Face.UP) pose.rotate(FACINGS[facing.ordinal()]);
    }

    private static Quaternionf rotation(Face facing) {
        var turn=new Quaternionf();
        return switch (facing) {
            case DOWN -> turn.rotationX(2*HALF_PI);
            case NORTH -> turn.rotationXYZ(HALF_PI,0,2*HALF_PI);
            case SOUTH -> turn.rotationX(HALF_PI);
            case WEST -> turn.rotationXYZ(HALF_PI,0,HALF_PI);
            case EAST -> turn.rotationXYZ(HALF_PI,0,-HALF_PI);
            case UP -> turn;
        };
    }
}
