package com.haikalat.check.performance;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Rotations;
import net.minecraft.client.model.ArmorStandModel;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Only invoked in the benchmark's disposable copies. No change to ordinary measurements. */
final class SceneFixture {
    static final String KIND = System.getProperty("hostperf.scene", "world");
    private static final String TAG = "hostperf.scene";
    private static final String ACCEPT = "Host", CANCEL = "Cancel";
    private static int accepted, canceled, names, posts, leashes, saddles, wings;

    private static boolean sampling;
    private static volatile BlockPos beacon;
    private static volatile BlockPos editPos;
    private static int edits;
    private static HostSections.Edit previous;
    private static boolean editsSettled;
    private static long patchedRows, rebuilds;
    private static int stands, birds, sheep;
    private static boolean poses() { return KIND.equals("poses"); }
    private static boolean vehicles() { return KIND.equals("vehicles"); }
    static boolean captureObjects() { return vehicles() || objects() || GalleryFixture.active(); }
    private static boolean creatures() { return KIND.equals("creatures"); }
    private static boolean actors() { return KIND.equals("actors") || creatures(); }
    static boolean objects() { return KIND.equals("objects") || poses() || actors(); }
    static boolean ready(Minecraft game) {
        if (GalleryFixture.active()) return GalleryFixture.ready(game);
        if (KIND.equals("edits")) return editPos!=null && game.level.getBlockState(editPos.below()).is(Blocks.STONE_BRICKS);
        return !objects() || beacon!=null && game.level.getBlockEntity(beacon) instanceof BeaconBlockEntity b
                && !b.getBeamSections().isEmpty();
    }

    /** Mutate the copied client's world only, through ordinary block notifications. Rebuilds
     * must settle between edits. Neither a direct Host invalidation nor a visibility reset is used. */
    static boolean edit(Minecraft game) {
        if (!KIND.equals("edits") || editsSettled) return false;
        var next=HostSections.editState(game.levelRenderer,editPos);
        if (edits==0) {
            patchedRows=rebuilds=0;
        } else if (next!=null) {
            if (previous==null) throw new AssertionError("Observer became active mid-edit");
            long patches=next.patchedRows()-previous.patchedRows();
            long rebuilt=next.rebuilds()-previous.rebuilds();
            System.out.println("HOSTPERF EDIT n="+edits+" previous="+previous+" current="+next);
            if (next.publication()==previous.publication() || next.uploads()<=previous.uploads())
                throw new AssertionError("Edited section was not republished");
            if (patches<0 || rebuilt<0 || patches+rebuilt==0)
                throw new AssertionError("No terrain table update after editing a visible solid");
            patchedRows+=patches;
            rebuilds+=rebuilt;
        }
        previous=next;
        if (edits==4) {
            editsSettled=true;
            return false;
        }
        var block=switch (edits++) {
            case 0 -> Blocks.GOLD_BLOCK;
            case 1 -> Blocks.DIAMOND_BLOCK;
            case 2 -> Blocks.IRON_BLOCK;
            default -> Blocks.EMERALD_BLOCK;
        };
        if (!game.level.setBlockAndUpdate(editPos,block.defaultBlockState()))
            throw new AssertionError("No change at edit " + edits);
        return true;
    }

    static void editsComplete(Minecraft game) {
        if (!KIND.equals("edits")) return;
        if (edits!=4 || !game.level.getBlockState(editPos).is(Blocks.EMERALD_BLOCK))
            throw new AssertionError("Did not observe the final material");
        if (!editsSettled) throw new AssertionError("Edit series ended before the last publication");
        System.out.println("HOSTPERF EDITS count="+edits+" patchedRows="+(previous==null ? -1 : patchedRows)
                +" rebuilds="+(previous==null ? -1 : rebuilds));
        edits=0;
        previous=null;
        editsSettled=false;
    }
    static boolean keep(Mob mob) { return objects() && mob.getTags().contains(TAG); }

    static void listen() {
        if (!objects()) return;
        NeoForge.EVENT_BUS.addListener(SceneFixture::pre);
        NeoForge.EVENT_BUS.addListener(SceneFixture::post);
        NeoForge.EVENT_BUS.addListener(SceneFixture::name);
    }

    private static void pre(RenderLivingEvent.Pre<?, ?> event) {
        if (actors() && sampling) ActorFixture.before(event);
        if (poses() && event.getEntity() instanceof ArmorStand stand) {
            stand.setHeadPose(new Rotations(sampling ? 21 : 0,-16,7));
            stand.setRightArmPose(new Rotations(-18,15,sampling ? 43 : 0));
            stand.setBodyPose(new Rotations(-8,30,13));
        }
        if (poses() && event.getEntity() instanceof Chicken bird) {
            bird.oFlap=bird.flap=1.125f;
            bird.oFlapSpeed=bird.flapSpeed=.375f;
        }
        if (event.getEntity() instanceof Pig pig && pig.isSaddled()) saddles++;
        if (event.getEntity() instanceof Mob mob && mob.getLeashHolder()!=null) leashes++;
        if (event.getEntity().getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA)) wings++;
        var tag = event.getEntity().getCustomName();
        if (tag == null) return;
        if (CANCEL.equals(tag.getString())) {
            event.setCanceled(true);
            canceled++;
        } else if (ACCEPT.equals(tag.getString())) accepted++;
    }

    private static void post(RenderLivingEvent.Post<?, ?> event) {
        if (actors() && sampling) ActorFixture.after(event);
        if (poses() && sampling) {
            if (event.getEntity() instanceof ArmorStand && event.getRenderer().getModel() instanceof ArmorStandModel stand) {
                if (Math.abs(stand.head.xRot-Math.toRadians(21))>1e-6
                        || Math.abs(stand.rightArm.zRot-Math.toRadians(43))>1e-6)
                    throw new AssertionError("Pre pose missing from current model at Post");
                stands++;
            }
            if (event.getEntity() instanceof Chicken) birds++;
            if (event.getEntity() instanceof Sheep) sheep++;
        }
        var tag = event.getEntity().getCustomName();
        if (tag == null) return;
        if (CANCEL.equals(tag.getString())) throw new AssertionError("Post after canceled Pre");
        if (ACCEPT.equals(tag.getString())) posts++;
    }

    private static void name(RenderNameTagEvent event) {
        var tag = event.getEntity().getCustomName();
        if (tag == null) return;
        if (CANCEL.equals(tag.getString())) throw new AssertionError("Name after canceled Pre");
        if (ACCEPT.equals(tag.getString())) names++;
    }

    static void begin() {
        sampling=true;
        if (actors()) ActorFixture.begin(creatures());
        if (vehicles()) VehicleFixture.begin();
        if (GalleryFixture.active()) GalleryFixture.begin();
        stands=birds=sheep=0;
        accepted = canceled = names = posts = leashes = saddles = wings = 0;
        if (KIND.equals("storm")) {
            var game = Minecraft.getInstance();
            var level = game.level;
            var center = game.gameRenderer.getMainCamera().getBlockPosition();
            int columns = 0;
            for (int dx = -5; dx <= 5; dx++) for (int dz = -5; dz <= 5; dz++) {
                var pos = center.offset(dx, 0, dz);
                var fall = level.getBiome(pos).value().getPrecipitationAt(pos);
                if (fall != Biome.Precipitation.NONE
                        && level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                        pos.getX(),pos.getZ()) < pos.getY()+5) columns++;
            }
            float rain = level.getRainLevel(0);
            if (rain < .99f || columns==0) throw new AssertionError("Missing weather, rain="+rain+" columns="+columns);
            System.out.println("HOSTPERF PRECIPITATION rain="+rain+" columns="+columns);
        }
    }

    static void verify() {
        sampling=false;
        if (actors()) ActorFixture.verify();
        if (vehicles()) VehicleFixture.verify();
        if (GalleryFixture.active()) GalleryFixture.verify();
        if (!objects()) return;
        if (!ready(Minecraft.getInstance())) throw new AssertionError("Beacon was not active during capture");
        if (poses()) {
            if (stands!=1 || birds<1 || sheep<1) throw new AssertionError("Missing animated fixture");
            System.out.println("HOSTPERF POSES stand="+stands+" chicken="+birds+" sheep="+sheep);
        }
        String result = " accepted=" + accepted + " canceled=" + canceled + " names=" + names + " posts=" + posts
                + " leashes=" + leashes + " saddles=" + saddles + " wings=" + wings;
        if (accepted != 1 || canceled != 1 || names != 1 || posts != 1 || leashes!=1 || saddles!=1 || wings!=(KIND.equals("actors")?2:1))
            throw new AssertionError("Living events" + result);
        System.out.println("HOSTPERF LIVING" + result);
    }

    static void prepare(MinecraftServer server, Vec3 origin) {
        var level = server.overworld();
        switch (KIND) {
            case "night" -> level.setDayTime(18000);
            case "sunset" -> level.setDayTime(12000);
            case "storm" -> {
                level.setWeatherParameters(0, 100000, true, false);
                level.setRainLevel(1);
                // The weather cycle is frozen. Explicitly send both notifications to the fixture client.
                for (var player : level.players()) {
                    player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.START_RAINING,0));
                    player.connection.send(new ClientboundGameEventPacket(ClientboundGameEventPacket.RAIN_LEVEL_CHANGE,1));
                }
            }
            case "border" -> {
                var border = level.getWorldBorder();
                border.setCenter(origin.x, origin.z);
                border.setSize(28);
            }
            case "vehicles" -> VehicleFixture.pool(level,BlockPos.containing(origin));
            case "objects", "poses", "actors", "creatures", "displays", "figures" -> build(level, BlockPos.containing(origin));
            case "edits" -> {
                var anchor=BlockPos.containing(origin).offset(2,-2,9);
                for (int dx=-3;dx<=3;dx++) for (int dz=-2;dz<=2;dz++) {
                    level.setBlockAndUpdate(anchor.offset(dx,-1,dz),Blocks.STONE_BRICKS.defaultBlockState());
                }
                level.setBlockAndUpdate(anchor,Blocks.BRICKS.defaultBlockState());
                editPos=anchor;
            }
        }
    }

    private static void build(ServerLevel level, BlockPos anchor) {
        int x = anchor.getX(), y = anchor.getY()-2, z = anchor.getZ();
        for (int dx = -8; dx <= 8; dx++) {
            for (int dz = 3; dz <= 16; dz++) {
                level.setBlockAndUpdate(new BlockPos(x+dx, y-1, z+dz), Blocks.STONE_BRICKS.defaultBlockState());
                for (int dy = 0; dy <= 5; dy++) {
                    level.setBlockAndUpdate(new BlockPos(x+dx, y+dy, z+dz), Blocks.AIR.defaultBlockState());
                }
            }
        }
        if (GalleryFixture.active()) {
            GalleryFixture.prepare(level, anchor.below(2));
            return;
        }
        level.setBlockAndUpdate(new BlockPos(x-3, y, z+6), Blocks.CHEST.defaultBlockState());
        var bed=Blocks.RED_BED.defaultBlockState().setValue(BedBlock.FACING,Direction.WEST);
        level.setBlock(new BlockPos(x+5,y,z+7),bed.setValue(BedBlock.PART,BedPart.FOOT),18);
        level.setBlock(new BlockPos(x+4,y,z+7),bed.setValue(BedBlock.PART,BedPart.HEAD),18);
        level.setBlockAndUpdate(new BlockPos(x-5,y,z+8),Blocks.BELL.defaultBlockState());
        level.setBlockAndUpdate(new BlockPos(x-6,y,z+9),Blocks.LIME_SHULKER_BOX.defaultBlockState()
                .setValue(ShulkerBoxBlock.FACING,Direction.NORTH));
        level.setBlockAndUpdate(new BlockPos(x+1,y,z+9),Blocks.PURPLE_SHULKER_BOX.defaultBlockState());
        var sign = new BlockPos(x+2, y, z+6);
        level.setBlockAndUpdate(sign, Blocks.OAK_SIGN.defaultBlockState().setValue(StandingSignBlock.ROTATION, 8));
        if (!(level.getBlockEntity(sign) instanceof SignBlockEntity board)) throw new IllegalStateException("Missing sign");
        board.updateText(text -> text.setMessage(1, Component.literal("Haikalat")), true);
        level.setBlockAndUpdate(new BlockPos(x, y, z+5), Blocks.GLASS.defaultBlockState());
        beacon=new BlockPos(x-2, y, z+13);
        level.setBlockAndUpdate(beacon, Blocks.BEACON.defaultBlockState());
        for (int dx = -3; dx <= -1; dx++) for (int dz = 12; dz <= 14; dz++) {
            level.setBlockAndUpdate(new BlockPos(x+dx, y-1, z+dz), Blocks.IRON_BLOCK.defaultBlockState());
        }
        for (int i = 0; i < 2; i++) {
            var stand = new ArmorStand(level, x+.5+i*2, y, z+8.5);
            stand.setShowArms(true);
            stand.setCustomName(Component.literal(i == 0 ? ACCEPT : CANCEL));
            stand.setCustomNameVisible(true);
            stand.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            if (i==0) stand.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            stand.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
            add(level, stand);
        }
        var cow = mob(level, EntityType.COW, x+4.5, y, z+10.5, false);
        var pig = (Pig)mob(level, EntityType.PIG, x-1.5, y, z+8.5, true);
        pig.equipSaddle(new ItemStack(Items.SADDLE),null);
        pig.setLeashedTo(cow,true);
        if (poses()) {
            mob(level,EntityType.CHICKEN,x-3.5,y,z+9.5,false);
            mob(level,EntityType.SHEEP,x+1.5,y,z+11.5,false);
        }
    }

    private static Mob mob(ServerLevel level, EntityType<? extends Mob> type, double x, int y, double z, boolean glow) {
        var entity = type.create(level);
        if (entity == null) throw new IllegalStateException("No fixture mob");
        entity.setPos(x, y, z);
        entity.addTag(TAG);
        entity.setSilent(true);
        entity.setNoAi(true);
        entity.setGlowingTag(glow);
        entity.setPersistenceRequired();
        add(level, entity);
        return entity;
    }

    private static void add(ServerLevel level, net.minecraft.world.entity.LivingEntity entity) {
        entity.setYRot(180);
        entity.setYBodyRot(180);
        entity.setYHeadRot(180);
        if (!level.addFreshEntity(entity)) throw new IllegalStateException("Failed to spawn " + entity);
    }

    private SceneFixture() {}
}
