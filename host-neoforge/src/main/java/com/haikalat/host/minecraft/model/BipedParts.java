package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Vector3f;

/** Publish the resolved pose to the borrowed parent so armor, capes and mod layers agree. */
final class BipedParts {
    static void apply(HumanoidModel<?> model, Motion motion) {
        var p = motion.pose;
        var o = motion.offsets;
        model.head.xRot = p.head.x;
        model.head.yRot = p.head.y;
        model.head.y = o.head;
        model.hat.copyFrom(model.head);
        model.body.xRot = p.body.x;
        model.body.yRot = p.body.y;
        model.body.y = o.body;
        model.rightArm.x = -o.shoulderX;
        model.leftArm.x = o.shoulderX;
        part(model.rightArm,p.rightArm,o.shoulder,o.shoulderZ);
        part(model.leftArm,p.leftArm,o.shoulder,-o.shoulderZ);
        part(model.rightLeg,p.rightLeg,o.hip,o.legZ);
        part(model.leftLeg,p.leftLeg,o.hip,o.legZ);
        if (motion.rig==Rig.ENDERMAN) {
            model.head.visible=true;
            model.head.z=model.hat.z=model.body.z=0;
            model.head.y=motion.headY;
        } else if (model instanceof PlayerModel<?> player) {
            player.leftPants.copyFrom(player.leftLeg);
            player.rightPants.copyFrom(player.rightLeg);
            player.leftSleeve.copyFrom(player.leftArm);
            player.rightSleeve.copyFrom(player.rightArm);
            player.jacket.copyFrom(player.body);
            player.cloak.y = o.capeY;
            player.cloak.z = o.capeZ;
        }
    }

    private static void part(ModelPart part, Vector3f pose, float y, float z) {
        part.y = y;
        part.z = z;
        part.setRotation(pose.x,pose.y,pose.z);
    }

    private BipedParts() {}
}
