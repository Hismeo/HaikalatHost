package com.haikalat.check.performance;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Squid;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.Painting;
import net.minecraft.world.entity.decoration.PaintingVariants;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Slime;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.block.entity.EnchantingTableBlockEntity;

/** Keep animation phase, light samples and entity order identical in independent JVMs. */
final class GalleryFixture {
    private static final int BASE=-1710500;
    private static volatile BlockPos origin;
    private static int count, checkpoint;

    static boolean active() {
        return "displays".equals(SceneFixture.KIND) || "figures".equals(SceneFixture.KIND);
    }

    private static boolean figures() { return "figures".equals(SceneFixture.KIND); }

    static void prepare(ServerLevel level, BlockPos floor) {
        if (!figures()) {
            BlockState[] row={
                    Blocks.RED_BANNER.defaultBlockState().setValue(BlockStateProperties.ROTATION_16,8),
                    Blocks.LECTERN.defaultBlockState().setValue(BlockStateProperties.HAS_BOOK,true),
                    Blocks.CONDUIT.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED,false),
                    Blocks.ZOMBIE_HEAD.defaultBlockState().setValue(BlockStateProperties.ROTATION_16,7),
                    Blocks.CAMPFIRE.defaultBlockState().setValue(BlockStateProperties.LIT,false),
                    Blocks.DECORATED_POT.defaultBlockState(),
                    Blocks.ENCHANTING_TABLE.defaultBlockState()
            };
            for (int i=0;i<row.length;i++) level.setBlockAndUpdate(site(floor,i),row[i]);
        }
        origin=floor;
    }

    private static BlockPos site(BlockPos floor, int index) {
        return floor.offset(2*index-6,0,(index&1)==0?9:6);
    }

    static boolean ready(Minecraft game) {
        BlockPos floor=origin;
        if (floor==null || !game.level.getBlockState(floor.offset(0,-1,6)).is(Blocks.STONE_BRICKS)) return false;
        if (!figures()) for (int i=0;i<7;i++) if (game.level.getBlockEntity(site(floor,i))==null) return false;
        return true;
    }

    static void begin() {
        var game=Minecraft.getInstance();
        var level=game.level;
        if (!ready(game)) throw new AssertionError("Gallery missing");
        if (!figures()) {
            var table=(EnchantingTableBlockEntity)level.getBlockEntity(site(origin,6));
            table.time=100+checkpoint;
            table.oOpen=table.open=.75f;
            table.oRot=table.rot=.4f+checkpoint;
            table.oFlip=table.flip=.2f+checkpoint*.31f;
            ((ConduitBlockEntity)level.getBlockEntity(site(origin,2))).tickCount=100+checkpoint;
            var fire=(CampfireBlockEntity)level.getBlockEntity(site(origin,4));
            fire.getItems().set(0,new ItemStack(Items.COOKED_BEEF));
            return;
        }
        EntityType<?>[] types={EntityType.SLIME, EntityType.MAGMA_CUBE, EntityType.COD, EntityType.SALMON,
                EntityType.TNT, EntityType.IRON_GOLEM, EntityType.BLAZE, EntityType.ENDERMAN, EntityType.GLOW_SQUID};
        for (int i=0;i<types.length;i++) {
            Entity e=types[i].create(level);
            if (e instanceof Slime s) {
                s.setSize(2,true);
                s.squish=s.oSquish=.2f+checkpoint*.06f;
            } else if (e instanceof Squid s) s.tentacleAngle=s.oldTentacleAngle=.4f+checkpoint*.1f;
            else if (e instanceof EnderMan tall) tall.setCarriedBlock(Blocks.GRAVEL.defaultBlockState());
            else if (e instanceof PrimedTnt tnt) tnt.setFuse(6-checkpoint);
            double x=i<5?2*i-4:3*(i-5)-5;
            float yaw=135+11*i;
            e.moveTo(game.player.getX()+x,origin.getY()+(i==2 || i==3 || i==8 ? .65:0),
                    game.player.getZ()+(i<5?6:10),yaw,0);
            if (e instanceof LivingEntity body) body.yBodyRot=body.yBodyRotO=body.yHeadRot=body.yHeadRotO=yaw;
            add(e);
        }
        var frame=new GlowItemFrame(level,origin.offset(0,2,8),Direction.NORTH);
        frame.setSilent(true);
        frame.setItem(new ItemStack(Items.STONE),false);
        frame.setRotation(checkpoint);
        add(frame);
        var art=level.registryAccess().registryOrThrow(Registries.PAINTING_VARIANT)
                .getHolderOrThrow(PaintingVariants.POOL);
        add(new Painting(level,origin.offset(5,2,9),Direction.NORTH,art));
    }

    private static void add(Entity actor) {
        var level=Minecraft.getInstance().level;
        if (level.getEntity(BASE+count)!=null) throw new AssertionError("Gallery id in use");
        actor.setId(BASE+count++);
        actor.tickCount=100+checkpoint;
        actor.setOldPosAndRot();
        level.addEntity(actor);
    }

    static void verify() {
        var level=Minecraft.getInstance().level;
        for (int i=0;i<count;i++) {
            var actor=level.getEntity(BASE+i);
            if (actor instanceof net.minecraft.world.entity.monster.Blaze blaze) {
                var renderer=Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(blaze);
                if (!(renderer instanceof net.minecraft.client.renderer.entity.BlazeRenderer fire))
                    throw new AssertionError("Expected original animation reference");
                var root=fire.getModel().root();
                var state=new StringBuilder("HOSTPERF BLAZE ").append(checkpoint);
                for (int part=0;part<12;part++) {
                    var joint=root.getChild("part"+part);
                    state.append(" ").append(joint.x).append(",").append(joint.y).append(",").append(joint.z);
                }
                System.out.println(state);
            }
            level.removeEntity(BASE+i,Entity.RemovalReason.DISCARDED);
        }
        System.out.println("HOSTPERF GALLERY "+SceneFixture.KIND+" "+(checkpoint++)+" actors="+count);
        count=0;
    }

    private GalleryFixture() {}
}
