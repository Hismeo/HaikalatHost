package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.BlockEntityBatch.Book;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.Kind;
import com.haikalat.host.renderer.api.input.BlockEntityBatch.State;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.model.ModelDraw;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.GameAngles;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

/** The two book displays share one immutable mesh and six borrowed motion channels. */
public final class Books {
    private static final float PI = (float)Math.PI;
    private final Matrix4f pose = new Matrix4f();
    private final Quaternionf turn = new Quaternionf();

    public void render(ModelDraw draw, State state, Matrix4fc base, float tick) {
        Book b = state.book;
        pose.set(base);
        if (state.kind == Kind.LECTERN) {
            pose.translate(.5f,1.0625f,.5f)
                    .rotate(turn.rotationY(-state.angle * (PI/180)))
                    .rotate(turn.rotationZ(67.5f * (PI/180))).translate(0,-.125f,0);
            pages(b,0,1.2f,.1f,.9f);
        } else {
            float time = b.time + tick;
            float yaw = rotation(b.oldRotation,b.rotation,tick);
            pose.translate(.5f,.75f,.5f).translate(0,.1f + GameAngles.sin(time*.1f)*.01f,0)
                    .rotate(turn.rotationY(-yaw)).rotate(turn.rotationZ(80 * (PI/180)));
            float flip = b.oldFlip + tick * (b.flip - b.oldFlip);
            pages(b,time,b.oldOpen + tick * (b.open - b.oldOpen),phase(flip+.25f),phase(flip+.75f));
        }
        draw.sharedAtlas(state.material,state.light,Style.SOLID);
        draw.draw(b.root,pose);
        if (state.damageTexture != 0) {
            draw.material(Slot.MAIN,Style.DAMAGE,state.damageTexture,state.light,-1);
            draw.draw(b.root,pose);
        }
    }

    static float rotation(float start, float end, float tick) {
        float delta = (end - start) % (2*PI);
        if (delta >= PI) delta -= 2*PI;
        if (delta < -PI) delta += 2*PI;
        return start + delta*tick;
    }

    static float phase(float value) {
        float fraction = value - (float)Math.floor(value);
        return Math.clamp(fraction*1.6f-.3f,0f,1f);
    }

    static void pages(Book b, float time, float open, float first, float second) {
        float spread = (1.25f + .1f*GameAngles.sin(.02f*time)) * open;
        b.leftCover.ry = PI + spread;
        b.rightCover.ry = -spread;
        b.leftPages.ry = spread;
        b.rightPages.ry = -spread;
        b.first.ry = spread - 2*spread*first;
        b.second.ry = spread - 2*spread*second;
        b.leftPages.x = b.rightPages.x = b.first.x = b.second.x = GameAngles.sin(spread) / 16;
    }
}
