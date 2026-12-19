package com.haikalat.host.minecraft.model;

import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.levelgen.SingleThreadedRandomSource;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import java.util.IdentityHashMap;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;

public final class Items {
    private static final Direction[] SIDES={Direction.DOWN,Direction.UP,Direction.NORTH,Direction.SOUTH,Direction.WEST,Direction.EAST,null};
    private final Minecraft game;
    private final TextureKeys textures;
    private final SingleThreadedRandomSource random=new SingleThreadedRandomSource(0);
    private final PoseStack pose=new PoseStack();
    private final IdentityHashMap<SimpleBakedModel,ItemMesh.Template> staticFaces=new IdentityHashMap<>();

    public Items(Minecraft game, TextureKeys textures) {
        this.game = game;
        this.textures = textures;
    }

    public boolean dropped(ItemEntity e, float tick, ItemMesh mesh) {
        var stack=e.getItem();
        if (!read(stack,null,e.getId(),ItemDisplayContext.GROUND,false,mesh)) return false;
        var flags=IClientItemExtensions.of(stack);
        mesh.spread=flags.shouldSpreadAsEntity(stack);
        mesh.bob=flags.shouldBobAsEntity(stack) ? (float)Math.sin((e.getAge()+tick)/10+e.bobOffs)*.1f+.1f : 0;
        mesh.spin=e.getSpin(tick);
        return true;
    }

    public boolean read(ItemStack stack, LivingEntity owner, int seed, ItemDisplayContext display,
                        boolean left, ItemMesh dest) {
        dest.reset();
        if (stack.isEmpty()) return true;
        if (stack.is(net.minecraft.world.item.Items.TRIDENT) || stack.is(net.minecraft.world.item.Items.SPYGLASS)) return false;
        return readModel(stack,game.getItemRenderer().getModel(stack,game.level,owner,seed),display,left,dest);
    }

    /** The caller retains the resolved model for a possible custom draw. Never invoke
     * a custom camera transform merely to decide whether to take the item. */
    public boolean fixed(ItemStack stack, BakedModel model, ItemMesh dest) {
        dest.reset();
        if (stack.is(net.minecraft.world.item.Items.TRIDENT) || stack.is(net.minecraft.world.item.Items.SPYGLASS)
                || model.getClass()!=SimpleBakedModel.class
                || model.getTransforms().getTransform(ItemDisplayContext.FIXED).getClass()!=ItemTransform.class)
            return false;
        return readModel(stack,model,ItemDisplayContext.FIXED,false,dest);
    }

    private boolean readModel(ItemStack stack, BakedModel model, ItemDisplayContext display, boolean left, ItemMesh dest) {
        if (model.isCustomRenderer()) return false;
        dest.count=stack.getCount();
        dest.seed=Item.getId(stack.getItem())+stack.getDamageValue();
        dest.volume=model.isGui3d();
        var scale=model.getTransforms().ground.scale;
        dest.scaleY=scale.y;
        dest.scaleZ=scale.z;
        var displayTransform=model.getClass()==SimpleBakedModel.class
                ? model.getTransforms().getTransform(display) : null;
        if (displayTransform!=null && displayTransform.getClass()==ItemTransform.class) {
            if (displayTransform!=ItemTransform.NO_TRANSFORM) {
                float mirror=left ? -1 : 1;
                dest.standardTransform=true;
                dest.translation.set(displayTransform.translation).mul(mirror,1,1);
                dest.rotation.set(displayTransform.rotation).mul(1,mirror,mirror);
                dest.scale.set(displayTransform.scale);
                dest.rightRotation.set(displayTransform.rightRotation).mul(1,mirror,mirror);
            }
        } else {
            pose.setIdentity();
            model=ClientHooks.handleCameraTransforms(pose,model,display,left);
            dest.transform.set(pose.last().pose());
        }
        if (model.isCustomRenderer()) return false;
        boolean direct = !(stack.getItem() instanceof BlockItem bi)
                || !(bi.getBlock() instanceof HalfTransparentBlock || bi.getBlock() instanceof StainedGlassPaneBlock);
        dest.texture=textures.key(InventoryMenu.BLOCK_ATLAS);
        if (stack.hasFoil()) dest.glint=textures.key(ItemRenderer.ENCHANTED_GLINT_ITEM);
        var passes=model.getRenderPasses(stack,direct);
        ItemMesh.Material selected=null;
        for (int passIndex=0;passIndex<passes.size();passIndex++) {
            var pass=passes.get(passIndex);
            var materials=pass.getRenderTypes(stack,direct);
            if (materials.size()!=1 || !pass.getClass().getPackageName().startsWith("net.minecraft.")) return false;
            var type=materials.getFirst();
            ItemMesh.Material material;
            if (type==Sheets.cutoutBlockSheet() || type==Sheets.solidBlockSheet()) material=ItemMesh.Material.CUTOUT;
            else if (type==Sheets.translucentCullBlockSheet()) material=ItemMesh.Material.TRANSLUCENT;
            else if (type==Sheets.translucentItemSheet()) material=ItemMesh.Material.SEPARATE_TRANSLUCENT;
            else return false;
            if (selected!=null && selected!=material) return false;
            selected=dest.material=material;
            // Only this exact implementation returns fixed face lists independent of the seed.
            // Overrides, camera transforms and material choices above still run for each stack.
            SimpleBakedModel fixed=passes.size()==1 && pass.getClass()==SimpleBakedModel.class
                    ? (SimpleBakedModel)pass : null;
            if (fixed!=null) {
                var cached=staticFaces.get(fixed);
                if (cached!=null) {
                    dest.borrow(cached);
                    if (dest.needsColors()) {
                        for (int i=0;i<dest.size();i++) {
                            int key=dest.face(i).tintIndex;
                            if (key>=0) dest.resolve(i,color(stack,key));
                        }
                    }
                    return true;
                }
            }
            for (var side : SIDES) {
                random.setSeed(42);
                var quads=pass.getQuads(null,side,random);
                for (int i=0; i<quads.size(); i++) {
                    var q=quads.get(i);
                    var n=q.getDirection();
                    int key=q.isTinted()?q.getTintIndex():-1;
                    dest.quad(q.getVertices(),key,n.getStepX(),n.getStepY(),n.getStepZ(),q.isShade());
                    if (key>=0) dest.resolve(dest.size()-1,color(stack,key));
                }
            }
            if (fixed!=null && staticFaces.size()<512) staticFaces.put(fixed,dest.freeze());
        }
        return true;
    }

    private int color(ItemStack stack,int index) {
        return Assets.rgba(game.getItemColors().getColor(stack,index));
    }
}
