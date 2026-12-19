package com.haikalat.host.minecraft.model;

import com.haikalat.host.minecraft.access.AgeableParts;
import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Model;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import net.minecraft.client.model.ArmorStandModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.SkeletonModel;
import net.minecraft.client.model.ZombieModel;
import net.minecraft.client.model.BoatModel;
import net.minecraft.client.model.ChestBoatModel;
import net.minecraft.client.model.ChestRaftModel;
import net.minecraft.client.model.MinecartModel;
import net.minecraft.client.model.RaftModel;
import net.minecraft.client.model.ChickenModel;
import net.minecraft.client.model.EndermanModel;
import net.minecraft.client.model.CowModel;
import net.minecraft.client.model.PigModel;
import net.minecraft.client.model.SheepFurModel;
import net.minecraft.client.model.SheepModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.ListModel;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Vector3f;
import java.lang.invoke.MethodHandles;
import java.util.IdentityHashMap;
import java.util.ArrayList;

public final class Models {
    static {
        // Resolve CPU model types here to keep JAR reads off the first visible draw.
        try {
            var lookup = MethodHandles.lookup();
            lookup.ensureInitialized(Node.class);
            lookup.ensureInitialized(Roots.class);
            lookup.ensureInitialized(CreatureParts.class);
        } catch (IllegalAccessException inaccessible) {
            throw new ExceptionInInitializerError(inaccessible);
        }
    }

    private final IdentityHashMap<ModelPart,Node> nodes = new IdentityHashMap<>();
    private final IdentityHashMap<EntityModel<?>,Roots> models = new IdentityHashMap<>();

    private static final class Node {
        final ModelPart source;
        final Node[] children;
        final Part part;
        Node(ModelPart source, Node[] children) {
            this.source=source;
            this.children=children;
            var parts = new Part[children.length];
            for (int i=0; i<children.length; i++) parts[i]=children[i].part;
            this.part=new Part(mesh(source),parts);
        }

        Part update() {
            ModelPart s=source;
            part.visible=s.visible;
            if (!part.visible) return part;
            part.hidden=s.skipDraw;
            part.x=s.x/16; part.y=s.y/16; part.z=s.z/16;
            part.rx=s.xRot; part.ry=s.yRot; part.rz=s.zRot;
            part.sx=s.xScale; part.sy=s.yScale; part.sz=s.zScale;
            for (var child : children) child.update();
            return part;
        }
    }

    private static Geometry mesh(ModelPart part) {
        int count=0;
        for (var cube : part.cubes) count+=cube.polygons.length;
        if (count==0) return Geometry.EMPTY;
        float[] data=new float[count*Geometry.STRIDE];
        int pos=0;
        for (var cube : part.cubes) {
            for (var face : cube.polygons) {
                data[pos++]=face.normal.x;
                data[pos++]=face.normal.y;
                data[pos++]=face.normal.z;
                for (var vertex : face.vertices) {
                    data[pos++]=vertex.pos.x/16;
                    data[pos++]=vertex.pos.y/16;
                    data[pos++]=vertex.pos.z/16;
                    data[pos++]=vertex.u;
                    data[pos++]=vertex.v;
                }
            }
        }
        return new Geometry(data);
    }

    private final class Roots {
        final Model model=new Model();
        final ArrayList<Node> parts=new ArrayList<>();
        final Rig rig;
        final CreatureParts creature;

        Roots(EntityModel<?> source) {
            if (source instanceof AgeableParts a) {
                model.head=roots(a.host$head());
                model.body=roots(a.host$body());
            } else if (source instanceof HierarchicalModel<?> hierarchy) {
                model.body=roots(java.util.List.of(hierarchy.root()));
            } else if (source instanceof ListModel<?> list) {
                model.body=roots(list.parts());
            } else throw new IllegalArgumentException("Missing part source "+source.getClass());
            Class<?> type=source.getClass();
            creature=CreatureParts.resolve(source);
            if (type==ArmorStandModel.class && model.head.length==1 && model.body.length==10) rig=Rig.STAND;
            else if ((type==CowModel.class || type==PigModel.class) && model.head.length==1 && model.body.length==5)
                rig=Rig.QUADRUPED;
            else if ((type==SheepModel.class || type==SheepFurModel.class) && model.head.length==1 && model.body.length==5)
                rig=Rig.SHEEP;
            else if (type==ChickenModel.class && model.head.length==3 && model.body.length==5) rig=Rig.CHICKEN;
            else if (type==PlayerModel.class && model.head.length==1 && model.body.length==11) rig=Rig.PLAYER;
            else if (type==ZombieModel.class && model.head.length==1 && model.body.length==6) rig=Rig.ZOMBIE;
            else if (type==SkeletonModel.class && model.head.length==1 && model.body.length==6) rig=Rig.SKELETON;
            else if (type==EndermanModel.class && model.head.length==1 && model.body.length==6) rig=Rig.ENDERMAN;
            else rig=creature==null?Rig.CUSTOM:creature.rig();
        }

        private Part[] roots(Iterable<ModelPart> roots) {
            var result=new ArrayList<Part>();
            for (var root : roots) {
                Node n=node(root);
                parts.add(n);
                result.add(n.part);
            }
            return result.toArray(Part[]::new);
        }

        // Root order comes from the exact built-in model's headParts/bodyParts. Keep the game
        // view current for armor and extension layers that inspect the animated parent.
        private ModelPart joint(int index) { return parts.get(index).source; }

        void bind(EntityModel<?> source, Motion motion) {
            var p=motion.pose;
            switch (rig) {
                case STAND -> {
                    rotate(joint(0),p.head);
                    rotate(joint(1),p.body);
                    rotate(joint(2),p.rightArm);
                    rotate(joint(3),p.leftArm);
                    joint(2).visible=joint(3).visible=motion.arms;
                    rotate(joint(4),p.rightLeg);
                    rotate(joint(5),p.leftLeg);
                    joint(6).copyFrom(joint(0));
                    for (int i=7;i<=9;i++) rotate(joint(i),p.body);
                    var plate=joint(10);
                    plate.visible=motion.plate;
                    plate.xRot=plate.zRot=0;
                    plate.yRot=motion.plateYaw;
                }
                case QUADRUPED, SHEEP -> {
                    head(joint(0),p.head);
                    if (rig==Rig.SHEEP) joint(0).y=motion.headY*16;
                    joint(2).xRot=p.rightLeg.x;
                    joint(3).xRot=p.leftLeg.x;
                    joint(4).xRot=p.rightArm.x;
                    joint(5).xRot=p.leftArm.x;
                }
                case CHICKEN -> {
                    for (int i=0;i<3;i++) head(joint(i),p.head);
                    joint(4).xRot=p.rightLeg.x;
                    joint(5).xRot=p.leftLeg.x;
                    joint(6).zRot=p.rightArm.z;
                    joint(7).zRot=p.leftArm.z;
                }
                case PLAYER, ZOMBIE, SKELETON, ENDERMAN -> BipedParts.apply((HumanoidModel<?>)source,motion);
                case CREEPER, SPIDER, VILLAGER, SLIME, MAGMA, SQUID, GHAST, BLAZE, COD, SALMON, GOLEM -> creature.apply(motion);
                case CUSTOM -> throw new IllegalStateException("Unknown joint layout");
            }
        }

        Model read(EntityModel<?> source) {
            for (int i=0; i<parts.size(); i++) parts.get(i).update();
            if (source instanceof AgeableParts a) {
                model.headScale=source.young && a.host$scaleHead() ? 1.5f/a.host$headScale() : 1;
                model.headY=source.young ? a.host$headY()/16 : 0;
                model.headZ=source.young ? a.host$headZ()/16 : 0;
                model.bodyScale=source.young ? 1/a.host$bodyScale() : 1;
                model.bodyY=source.young ? a.host$bodyY()/16 : 0;
            }
            return model;
        }
    }

    private Node node(ModelPart src) {
        Node result=nodes.get(src);
        if (result!=null) return result;
        var children=new Node[src.children.size()];
        int i=0;
        for (var child : src.children.values()) children[i++]=node(child);
        result=new Node(src,children);
        nodes.put(src,result);
        return result;
    }

    public Part part(ModelPart source) { return node(source).update(); }

    public static boolean supports(EntityModel<?> source) {
        return source instanceof AgeableParts || source instanceof HierarchicalModel<?> || source instanceof ListModel<?>;
    }

    private static void head(ModelPart part, Vector3f angles) {
        part.xRot=angles.x;
        part.yRot=angles.y;
    }

    private static void rotate(ModelPart part, Vector3f angles) {
        head(part,angles);
        part.zRot=angles.z;
    }

    private Roots roots(EntityModel<?> source) {
        var cached=models.get(source);
        if (cached==null) models.put(source,cached=new Roots(source));
        return cached;
    }

    /** Keep the borrowed model coherent for later layers without asking the game to animate it again. */
    public void publishWings(EntityModel<?> source, Model model) {
        var parts=roots(source);
        for (int i=0;i<2;i++) {
            var target=parts.joint(i);
            var p=model.body[i];
            target.y=p.y*16;
            target.setRotation(p.rx,p.ry,p.rz);
        }
    }

    public boolean vehicle(EntityModel<?> source, Motion motion, boolean boat) {
        var type=source.getClass();
        if (!boat) return type==MinecartModel.class;
        boolean raft=type==RaftModel.class || type==ChestRaftModel.class;
        if (!raft && type!=BoatModel.class && type!=ChestBoatModel.class) return false;
        int left=raft ? 1 : 5;
        var model=roots(source);
        if (model.parts.size()<left+2) return false;
        head(model.joint(left),motion.pose.leftArm);
        head(model.joint(left+1),motion.pose.rightArm);
        return true;
    }

    public Rig rig(EntityModel<?> source) { return roots(source).rig; }
    public Model sample(EntityModel<?> source) { return roots(source).read(source); }

    public Model posed(EntityModel<?> source, Motion motion) {
        Roots data=roots(source);
        if (motion.rig!=data.rig) throw new IllegalArgumentException("Wrong joint layout");
        data.bind(source,motion);
        return data.read(source);
    }
}
