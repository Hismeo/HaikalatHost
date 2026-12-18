package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import net.minecraft.client.model.BlazeModel;
import net.minecraft.client.model.CreeperModel;
import net.minecraft.client.model.CodModel;
import net.minecraft.client.model.SalmonModel;
import net.minecraft.client.model.IronGolemModel;
import net.minecraft.client.model.GhastModel;
import net.minecraft.client.model.LavaSlimeModel;
import net.minecraft.client.model.SlimeModel;
import net.minecraft.client.model.SquidModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.SpiderModel;
import net.minecraft.client.model.VillagerModel;
import net.minecraft.client.model.geom.ModelPart;

/** Resolve the built-in child names once per baked root. Publish only the animated
 * axes so other fields changed during the pre-event survive the update. */
record CreatureParts(Rig rig, ModelPart[] joints) {
    static CreatureParts resolve(EntityModel<?> source) {
        if (!(source instanceof HierarchicalModel<?> tree)) return null;
        Class<?> type=source.getClass();
        if (type==SlimeModel.class) return bind(Rig.SLIME,tree.root());
        if (type==LavaSlimeModel.class) return segments(Rig.MAGMA,tree.root(),"cube",8);
        if (type==GhastModel.class) return segments(Rig.GHAST,tree.root(),"tentacle",9);
        if (type==SquidModel.class) return segments(Rig.SQUID,tree.root(),"tentacle",8);
        if (type==BlazeModel.class) return segments(Rig.BLAZE,tree.root(),"part",12);
        if (type==CodModel.class) return bind(Rig.COD,tree.root(),"tail_fin");
        if (type==SalmonModel.class) return bind(Rig.SALMON,tree.root(),"body_back");
        if (type==IronGolemModel.class) return bind(Rig.GOLEM,tree.root(),"head","right_arm","left_arm","right_leg","left_leg");
        if (type==CreeperModel.class) {
            // The creeper model binds its right joints to the left-named children.
            return bind(Rig.CREEPER,tree.root(),"head","left_hind_leg","right_hind_leg",
                    "left_front_leg","right_front_leg");
        }
        if (type==SpiderModel.class) {
            return bind(Rig.SPIDER,tree.root(),"head","right_hind_leg","left_hind_leg",
                    "right_middle_hind_leg","left_middle_hind_leg","right_middle_front_leg",
                    "left_middle_front_leg","right_front_leg","left_front_leg");
        }
        if (type==VillagerModel.class) return bind(Rig.VILLAGER,tree.root(),"head","right_leg","left_leg");
        return null;
    }

    private static CreatureParts segments(Rig rig,ModelPart root,String prefix,int count) {
        var names=new String[count+(rig==Rig.BLAZE?1:0)];
        for (int i=0;i<count;i++) names[i]=prefix+i;
        if (rig==Rig.BLAZE) names[count]="head";
        return bind(rig,root,names);
    }

    private static CreatureParts bind(Rig rig, ModelPart root, String... names) {
        var nodes=new ModelPart[names.length];
        for (int i=0;i<names.length;i++) {
            if (!root.hasChild(names[i])) return null;
            nodes[i]=root.getChild(names[i]);
        }
        return new CreatureParts(rig,nodes);
    }

    private static void head(ModelPart joint,Motion m) {
        joint.xRot=m.pose.head.x;
        joint.yRot=m.pose.head.y;
    }

    void apply(Motion m) {
        var p=m.pose;
        switch (rig) {
            case SLIME -> { }
            case SALMON, COD -> joints[0].yRot=m.segments[0];
            case GOLEM -> {
                head(joints[0],m);
                joints[1].xRot=p.rightArm.x;
                joints[2].xRot=p.leftArm.x;
                joints[3].xRot=p.rightLeg.x;
                joints[4].xRot=p.leftLeg.x;
                joints[3].yRot=joints[4].yRot=0;
            }
            case MAGMA -> {
                for (int i=0;i<joints.length;i++) joints[i].y=m.segments[i];
            }
            case GHAST -> {
                for (int i=0;i<joints.length;i++) joints[i].xRot=m.segments[i];
            }
            case SQUID -> {
                for (var joint:joints) joint.xRot=m.bob;
            }
            case BLAZE -> {
                head(joints[12],m);
                for (int i=0;i<12;i++) {
                    int at=i*3;
                    joints[i].setPos(m.segments[at],m.segments[at+1],m.segments[at+2]);
                }
            }
            case CREEPER -> {
                head(joints[0],m);
                joints[1].xRot=p.rightLeg.x;
                joints[2].xRot=p.leftLeg.x;
                joints[3].xRot=p.rightArm.x;
                joints[4].xRot=p.leftArm.x;
            }
            case SPIDER -> {
                head(joints[0],m);
                for (int pair=0;pair<4;pair++) {
                    var right=joints[2*pair+1];
                    var left=joints[2*pair+2];
                    right.yRot=m.legYaw[pair];
                    left.yRot=-right.yRot;
                    right.zRot=m.legRoll[pair];
                    left.zRot=-right.zRot;
                }
            }
            case VILLAGER -> {
                head(joints[0],m);
                joints[0].zRot=p.head.z;
                joints[1].xRot=p.rightLeg.x;
                joints[2].xRot=p.leftLeg.x;
                joints[1].yRot=joints[2].yRot=0;
            }
            default -> throw new IllegalStateException("Unexpected creature rig "+rig);
        }
    }
}
