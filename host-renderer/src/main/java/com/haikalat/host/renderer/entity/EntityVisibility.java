package com.haikalat.host.renderer.entity;

import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.input.EntityBatch;
import com.haikalat.host.renderer.api.input.EntityBatch.Row;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.scene.Frustum;
import org.joml.Matrix4fc;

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

    static boolean ordinary(Row row, EntityBatch.State s) {
        return !row.noCull && !row.camera && row.range==EntityBatch.Range.DEFAULT
                && !s.player && !s.rider && !s.spectator && !s.sleeping && !s.ghost && !s.tether.attached
                && s.outline==0 && !s.customOutline && s.rig!=EntityBatch.Rig.CUSTOM;
    }

    /** A standard culling box can be smaller than the posed body. Check both, including any
     * translated/scaled pose returned by RenderLiving.Pre. The margin covers float rounding. */
    static boolean contained(Row row, Model model, Matrix4fc pose, FrameInput f, int x, int y, int z) {
        return contained(row,model,pose,f,x,y,z,null);
    }

    static boolean contained(Row row, Model model, Matrix4fc pose, FrameInput f, int x, int y, int z,
                             EntityBatch.State unposed) {
        return contained(row,model,null,pose,f,x,y,z,unposed);
    }

    static boolean contained(Row row, Model model, Model layer, Matrix4fc pose, FrameInput f, int x, int y, int z,
                             EntityBatch.State unposed) {
        double x0=x*16., y0=y*16., z0=z*16.;
        if (!(row.minX>x0+.5 && row.maxX<x0+15.5 && row.minY>y0+.5 && row.maxY<y0+15.5
                && row.minZ>z0+.5 && row.maxZ<z0+15.5 && row.minX<row.maxX && row.minY<row.maxY && row.minZ<row.maxZ)
                || pose.m03()!=0 || pose.m13()!=0 || pose.m23()!=0 || pose.m33()!=1) return false;
        double r=radius(model,unposed);
        if (layer!=null) r=Math.max(r,radius(layer,unposed));
        if (unposed!=null) {
            if (unposed.adjustment!=EntityBatch.Adjustment.NONE || unposed.sleeping || unposed.upsideDown
                    || unposed.swim!=0 || unposed.flight!=0) return false;
            // Bound all rotations about the base, including the extra translations in BodyPose.
            double extra=switch (unposed.rig) {
                case QUADRUPED, CHICKEN, SHEEP, GOLEM -> 0;
                case CREEPER -> unposed.swelling==0 && unposed.textureScale==1 ? 0 : Double.NaN;
                case COD -> unposed.beached ? Double.NaN : 0;
                case SALMON -> unposed.beached ? Double.NaN : .4;
                case SQUID -> unposed.textureScale==1 ? 1.7 : Double.NaN;
                default -> Double.NaN;
            };
            r=((r+1.501)*Math.abs(unposed.textureScale)+extra)*Math.abs(unposed.scale);
        }
        return Math.abs(f.x()+pose.m30()-x0-8)+r*length(pose.m00(),pose.m10(),pose.m20()) < 7.95
                && Math.abs(f.y()+pose.m31()-y0-8)+r*length(pose.m01(),pose.m11(),pose.m21()) < 7.95
                && Math.abs(f.z()+pose.m32()-z0-8)+r*length(pose.m02(),pose.m12(),pose.m22()) < 7.95;
    }

    private static double radius(Model model, EntityBatch.State unposed) {
        double head=radius(model.head);
        if (unposed!=null && unposed.rig==EntityBatch.Rig.SHEEP) {
            if (model.head.length!=1) return Double.NaN;
            // JointPose.walk moves the sheep's head in both the base and wool models.
            head+=Math.abs((6+9*unposed.grazing)/16-model.head[0].y);
        }
        head=Math.abs(model.headScale)*(Math.hypot(model.headY,model.headZ)+head);
        double body=Math.abs(model.bodyScale)*(Math.abs(model.bodyY)+radius(model.body));
        return Math.max(head,body);
    }

    private static double radius(Part[] parts) {
        double result=0;
        for (Part part : parts) {
            if (!part.visible) continue;
            double r=Math.max(part.hidden ? 0 : part.meshRadius(),radius(part.children));
            double scale=Math.max(Math.abs(part.sx),Math.max(Math.abs(part.sy),Math.abs(part.sz)));
            result=Math.max(result,length(part.x,part.y,part.z)+scale*r);
        }
        return result;
    }

    private static double length(double x, double y, double z) {
        return Math.sqrt(x*x+y*y+z*z);
    }

    private EntityVisibility() {}
}
