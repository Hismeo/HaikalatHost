package com.haikalat.host.minecraft.entity;

import com.haikalat.host.minecraft.model.Assets;
import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.model.Models;
import com.haikalat.host.minecraft.model.Items;
import com.haikalat.host.renderer.api.asset.ItemMesh;
import com.haikalat.host.minecraft.model.WorldFont;
import com.haikalat.host.minecraft.overlay.Cracks;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.BlockEntityBatch;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.*;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.Material;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.core.BlockPos;
import net.minecraft.util.FormattedCharSequence;
import com.haikalat.host.minecraft.scene.PackedLight;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.resources.model.BakedModel;
import java.util.Optional;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.RotationSegment;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import java.time.LocalDate;
import java.util.HashMap;

public final class BlockInput implements BlockEntityBatch {
    private final Minecraft game;
    private final ClientLevel level;
    private final Models models;
    private final Items items;
    private final SkullAssets skulls;
    private ItemStack borrowedStack;
    private BakedModel borrowedModel;
    private final WorldFont font;
    private final Cracks damage;
    private final RenderBuffers buffers;
    private final HashMap<ModelLayerLocation,ModelPart> baked=new HashMap<>();
    private final HashMap<Material,Sprite> materials=new HashMap<>();
    private final PoseStack pose=new PoseStack();
    private final Matrix4f temp=new Matrix4f();
    private final boolean holiday;
    private BlockEntity current;
    private BlockEntityRenderer<BlockEntity> renderer;
    private Camera camera;
    private boolean outlines;
    private int stage;
    private long position;
    private boolean global;
    private float tick;

    private final DrawCoverage.Category coverage;

    public BlockInput(Minecraft game, ClientLevel level, RenderBuffers buffers, Models models, Items items, WorldFont font,
                      Cracks damage, DrawCoverage.Category coverage) {
        this.coverage=coverage;
        this.game=game;
        this.level=level;
        this.buffers=buffers;
        this.models=models;
        this.items=items;
        this.skulls=new SkullAssets(game,models);
        this.font=font;
        this.damage=damage;
        var date=LocalDate.now();
        holiday=date.getMonthValue()==12 && date.getDayOfMonth()>=24 && date.getDayOfMonth()<=26;
    }

    public void prepare(Camera camera,float tick,boolean outlines) {
        this.camera=camera;
        this.tick=tick;
        this.outlines=outlines;
    }

    @Override public boolean lookup(long key, boolean global, State s) {
        var pos=BlockPos.of(key);
        current=level.getBlockEntity(pos);
        if (current==null || current.isRemoved() || !current.hasLevel() || !current.getType().isValid(current.getBlockState())) return false;
        renderer=game.getBlockEntityRenderDispatcher().getRenderer(current);
        if (renderer==null) return false;
        this.global=global;
        position=key;
        s.x=pos.getX(); s.y=pos.getY(); s.z=pos.getZ();
        s.kind=kind(s,current.getBlockState(),renderer.getClass());
        if (s.kind!=Kind.EXTENSION) return true;
        if (!renderer.shouldRender(current,camera.getPosition())) return false;
        var box=renderer.getRenderBoundingBox(current);
        s.minX=(float)(box.minX-s.x); s.minY=(float)(box.minY-s.y); s.minZ=(float)(box.minZ-s.z);
        s.maxX=(float)(box.maxX-s.x); s.maxY=(float)(box.maxY-s.y); s.maxZ=(float)(box.maxZ-s.z);
        s.unbounded=!Float.isFinite(s.minX+s.maxX+s.minY+s.maxY+s.minZ+s.maxZ);
        return true;
    }

    /** Resolve before sampling light, materials or animation. A renderer subclass can
     * change its visibility rules as well as its draw, even for a familiar block. */
    private Kind kind(State s, BlockState state, Class<?> type) {
        if (type==ChestRenderer.class && current instanceof LidBlockEntity
                && state.getBlock() instanceof AbstractChestBlock<?>) return Kind.CHEST;
        if ((type==SignRenderer.class || type==HangingSignRenderer.class) && current instanceof SignBlockEntity) {
            s.standing=state.getBlock() instanceof StandingSignBlock;
            s.hanging=type==HangingSignRenderer.class;
            return Kind.SIGN;
        }
        if (type==BeaconRenderer.class && current instanceof BeaconBlockEntity) return Kind.BEACON;
        if (type==EnchantTableRenderer.class && current instanceof EnchantingTableBlockEntity) return Kind.ENCHANTING_TABLE;
        if (type==LecternRenderer.class && current instanceof LecternBlockEntity
                && state.getBlock() instanceof LecternBlock) return state.getValue(LecternBlock.HAS_BOOK) ? Kind.LECTERN : Kind.EMPTY;
        if (type==CampfireRenderer.class && current instanceof CampfireBlockEntity
                && state.hasProperty(CampfireBlock.FACING)) return Kind.CAMPFIRE;
        if (type==SkullBlockRenderer.class && current instanceof SkullBlockEntity && SkullAssets.accepts(s,state))
            return Kind.SKULL;
        if (type==ConduitRenderer.class && current instanceof ConduitBlockEntity) return Kind.CONDUIT;
        if (type==BannerRenderer.class && current instanceof BannerBlockEntity
                && (state.getBlock() instanceof BannerBlock || state.getBlock() instanceof WallBannerBlock)) {
            s.standing=state.getBlock() instanceof BannerBlock;
            return Kind.BANNER;
        }
        if (type==DecoratedPotRenderer.class && current instanceof DecoratedPotBlockEntity) return Kind.DECORATED_POT;
        if (type==BedRenderer.class && current instanceof BedBlockEntity && state.getBlock() instanceof BedBlock) return Kind.BED;
        if (type==BellRenderer.class && current instanceof BellBlockEntity) return Kind.BELL;
        if (type==ShulkerBoxRenderer.class && current instanceof ShulkerBoxBlockEntity
                && state.hasProperty(ShulkerBoxBlock.FACING)) return Kind.SHULKER_BOX;
        return Kind.EXTENSION;
    }

    @Override public void sample(State s) {
        s.outline=outlines && current.hasCustomOutlineRendering(game.player);
        coverage.route(renderer.getClass(),s.kind!=Kind.EXTENSION);
        if (s.kind==Kind.EMPTY) return;
        stage=global ? -1 : damage.stage(position);
        s.damageTexture=damage.texture(stage);
        var pos=current.getBlockPos();
        var state=current.getBlockState();
        s.light=PackedLight.read(level,state,pos);
        switch (s.kind) {
            case CHEST -> chest((LidBlockEntity)current,(AbstractChestBlock<?>)state.getBlock(),s);
            case SIGN -> sign((SignBlockEntity)current,s,s.hanging);
            case BEACON -> beacon((BeaconBlockEntity)current,s);
            case ENCHANTING_TABLE -> {
                book(s);
                var b=s.book;
                var table=(EnchantingTableBlockEntity)current;
                b.time=table.time;
                b.oldRotation=table.oRot;
                b.rotation=table.rot;
                b.oldFlip=table.oFlip;
                b.flip=table.flip;
                b.oldOpen=table.oOpen;
                b.open=table.open;
            }
            case LECTERN -> {
                book(s);
                s.angle=state.getValue(LecternBlock.FACING).getClockWise().toYRot();
            }
            case CAMPFIRE -> {
                s.itemSlots=((CampfireBlockEntity)current).getItems().size();
                s.itemDirection=state.getValue(CampfireBlock.FACING).get2DDataValue();
            }
            case SKULL -> skulls.read(s,(SkullBlockEntity)current,tick);
            case CONDUIT -> conduit((ConduitBlockEntity)current,s);
            case BANNER -> banner((BannerBlockEntity)current,s);
            case DECORATED_POT -> pot((DecoratedPotBlockEntity)current,s);
            case BED -> bed((BedBlockEntity)current,s);
            case BELL -> {
                var bell=(BellBlockEntity)current;
                s.body=models.part(bake(ModelLayers.BELL).getChild("bell_body"));
                s.material=sprite(BellRenderer.BELL_RESOURCE_LOCATION);
                s.facing=bell.clickDirection==null ? null : Assets.face(bell.clickDirection);
                s.swingTime=bell.shaking ? bell.ticks+tick : 0;
            }
            case SHULKER_BOX -> {
                var box=(ShulkerBoxBlockEntity)current;
                var root=bake(ModelLayers.SHULKER);
                s.body=models.part(root.getChild("base"));
                s.lid=models.part(root.getChild("lid"));
                s.facing=Assets.face(state.getValue(ShulkerBoxBlock.FACING));
                s.open=box.getProgress(tick);
                s.material=sprite(box.getColor()==null ? Sheets.DEFAULT_SHULKER_TEXTURE_LOCATION
                        : Sheets.SHULKER_TEXTURE_LOCATION.get(box.getColor().getId()));
            }
            case EXTENSION, EMPTY -> { }
        }
    }

    private void conduit(ConduitBlockEntity block,State s) {
        var c=s.conduit;
        if (c.shell==null) {
            c.shell=models.part(bake(ModelLayers.CONDUIT_SHELL));
            c.cage=models.part(bake(ModelLayers.CONDUIT_CAGE));
            c.wind=models.part(bake(ModelLayers.CONDUIT_WIND));
            c.eye=models.part(bake(ModelLayers.CONDUIT_EYE));
            c.casing=sprite(ConduitRenderer.SHELL_TEXTURE);
            c.activeCasing=sprite(ConduitRenderer.ACTIVE_SHELL_TEXTURE);
            c.horizontal=sprite(ConduitRenderer.WIND_TEXTURE);
            c.vertical=sprite(ConduitRenderer.VERTICAL_WIND_TEXTURE);
            c.open=sprite(ConduitRenderer.OPEN_EYE_TEXTURE);
            c.closed=sprite(ConduitRenderer.CLOSED_EYE_TEXTURE);
        }
        c.time=block.tickCount;
        c.active=block.isActive();
        c.hunting=block.isHunting();
        c.rotation=block.getActiveRotation(c.active ? tick : 0);
        c.yaw=camera.getYRot();
        c.pitch=camera.getXRot();
    }

    private void banner(BannerBlockEntity block,State s) {
        var banner=s.banner;
        var state=block.getBlockState();
        s.angle=s.standing ? RotationSegment.convertToDegrees(state.getValue(BannerBlock.ROTATION))
                : state.getValue(WallBannerBlock.FACING).toYRot();
        if (banner.cloth==null) {
            var root=bake(ModelLayers.BANNER);
            banner.pole=models.part(root.getChild("pole"));
            banner.bar=models.part(root.getChild("bar"));
            banner.cloth=models.part(root.getChild("flag"));
        }
        s.material=sprite(ModelBakery.BANNER_BASE);
        banner.time=level.getGameTime();
        banner.patterns[0]=sprite(Sheets.BANNER_BASE);
        banner.tints[0]=Assets.rgba(block.getBaseColor().getTextureDiffuseColor());
        var layers=block.getPatterns().layers();
        banner.count=Math.min(layers.size()+1,banner.patterns.length);
        for (int i=1;i<banner.count;i++) {
            var layer=layers.get(i-1);
            banner.patterns[i]=sprite(Sheets.getBannerMaterial(layer.pattern()));
            banner.tints[i]=Assets.rgba(layer.color().getTextureDiffuseColor());
        }
    }

    private void book(State s) {
        s.material=sprite(EnchantTableRenderer.BOOK_LOCATION);
        var b=s.book;
        if (b.root!=null) return;
        var root=bake(ModelLayers.BOOK);
        b.leftCover=models.part(root.getChild("left_lid"));
        b.rightCover=models.part(root.getChild("right_lid"));
        b.leftPages=models.part(root.getChild("left_pages"));
        b.rightPages=models.part(root.getChild("right_pages"));
        b.first=models.part(root.getChild("flip_page1"));
        b.second=models.part(root.getChild("flip_page2"));
        b.root=models.part(root);
    }

    private void pot(DecoratedPotBlockEntity block,State s) {
        var pot=s.pot;
        if (pot.parts[0]==null) {
            var base=bake(ModelLayers.DECORATED_POT_BASE);
            var sides=bake(ModelLayers.DECORATED_POT_SIDES);
            pot.parts[0]=models.part(base.getChild("neck"));
            pot.parts[1]=models.part(base.getChild("top"));
            pot.parts[2]=models.part(base.getChild("bottom"));
            pot.parts[3]=models.part(sides.getChild("front"));
            pot.parts[4]=models.part(sides.getChild("back"));
            pot.parts[5]=models.part(sides.getChild("left"));
            pot.parts[6]=models.part(sides.getChild("right"));
        }
        s.angle=block.getDirection().toYRot();
        var wobble=block.lastWobbleStyle;
        pot.duration=wobble==null ? 0 : wobble.duration;
        pot.positive=wobble==DecoratedPotBlockEntity.WobbleStyle.POSITIVE;
        pot.elapsed=level.getGameTime()-block.wobbleStartedAtTick;
        s.material=sprite(Sheets.DECORATED_POT_BASE);
        var sides=block.getDecorations();
        pot.sides[0]=sherd(sides.front());
        pot.sides[1]=sherd(sides.back());
        pot.sides[2]=sherd(sides.left());
        pot.sides[3]=sherd(sides.right());
    }

    private Sprite sherd(Optional<Item> item) {
        if (item.isPresent()) {
            var pattern=Sheets.getDecoratedPotMaterial(DecoratedPotPatterns.getPatternFromItem(item.get()));
            if (pattern!=null) return sprite(pattern);
        }
        return sprite(Sheets.DECORATED_POT_SIDE);
    }

    private void bed(BedBlockEntity bed, State s) {
        var state=bed.getBlockState();
        s.angle=state.getValue(BedBlock.FACING).toYRot();
        boolean head=state.getValue(BedBlock.PART)==BedPart.HEAD;
        s.body=models.part(bake(head ? ModelLayers.BED_HEAD : ModelLayers.BED_FOOT));
        s.material=sprite(Sheets.BED_TEXTURES[bed.getColor().getId()]);
        var pair=DoubleBlockCombiner.combineWithNeigbour(BlockEntityType.BED,BedBlock::getBlockType,
                BedBlock::getConnectedDirection,BedBlock.FACING,state,level,bed.getBlockPos(),(world,pos) -> false);
        s.light=pair.apply(new BrightnessCombiner<>()).applyAsInt(s.light);
    }

    private ModelPart bake(ModelLayerLocation layer) {
        return baked.computeIfAbsent(layer,key -> game.getEntityModels().bakeLayer(key));
    }

    private Sprite sprite(Material material) {
        return materials.computeIfAbsent(material,m -> Assets.sprite(m.sprite(),game.getTextureManager().getTexture(m.atlasLocation()).getId()));
    }

    private void chest(LidBlockEntity lid, AbstractChestBlock<?> chest, State s) {
        var state=current.getBlockState();
        var type=state.hasProperty(ChestBlock.TYPE)?state.getValue(ChestBlock.TYPE):ChestType.SINGLE;
        s.angle=state.getValue(ChestBlock.FACING).toYRot();
        s.open=lid.getOpenNess(tick);
        if (type!=ChestType.SINGLE && current instanceof ChestBlockEntity block) {
            var pair=chest.combine(state,level,current.getBlockPos(),true);
            s.open=pair.apply(ChestBlock.opennessCombiner(block)).get(tick);
            s.light=pair.apply(new BrightnessCombiner<>()).applyAsInt(s.light);
        }
        var root=bake(switch(type) {
            case SINGLE -> ModelLayers.CHEST;
            case LEFT -> ModelLayers.DOUBLE_CHEST_LEFT;
            case RIGHT -> ModelLayers.DOUBLE_CHEST_RIGHT;
        });
        s.body=models.part(root.getChild("bottom"));
        s.lock=models.part(root.getChild("lock"));
        s.lid=models.part(root.getChild("lid"));
        s.material=sprite(Sheets.chooseMaterial(current,type,holiday));
    }

    private void sign(SignBlockEntity sign,State s,boolean hanging) {
        var state=sign.getBlockState();
        var block=(SignBlock)state.getBlock();
        var wood=SignBlock.getWoodType(block);
        var root=bake(hanging?ModelLayers.createHangingSignModelName(wood):ModelLayers.createSignModelName(wood));
        s.angle=block.getYRotationDegrees(state);
        if (hanging) {
            boolean wall=!(block instanceof CeilingHangingSignBlock);
            boolean attached=!wall && state.getValue(BlockStateProperties.ATTACHED);
            root.getChild("plank").visible=wall;
            root.getChild("normalChains").visible=!attached;
            root.getChild("vChains").visible=attached;
        } else root.getChild("stick").visible=s.standing;
        s.body=models.part(root);
        s.material=sprite(hanging?Sheets.getHangingSignMaterial(wood):Sheets.getSignMaterial(wood));
        s.lineHeight=sign.getTextLineHeight();
        lines(sign.getFrontText(),s.front,sign.getMaxTextLineWidth());
        lines(sign.getBackText(),s.back,sign.getMaxTextLineWidth());
    }

    private void lines(SignText text,Side side,int width) {
        var messages=text.getRenderMessages(game.isTextFilteringEnabled(),component -> {
            var split=game.font.split(component,width);
            return split.isEmpty()?FormattedCharSequence.EMPTY:split.getFirst();
        });
        side.glowing=text.hasGlowingText();
        int color=text.getColor().getTextColor();
        if (!side.glowing) color=(int)((color>>16&255)*.4)<<16|(int)((color>>8&255)*.4)<<8|(int)((color&255)*.4);
        for (int i=0; i<4; i++) font.shape(messages[i],color,side.lines[i]);
    }

    private void beacon(BeaconBlockEntity beacon,State s) {
        s.beamTexture=game.getTextureManager().getTexture(BeaconRenderer.BEAM_LOCATION).getId();
        s.beamTime=Math.floorMod(level.getGameTime(),40)+tick;
        var sections=beacon.getBeamSections();
        s.beams=sections.size();
        if (s.beams>s.height.length) { s.height=new int[s.beams]; s.color=new int[s.beams]; }
        for (int i=0; i<s.beams; i++) {
            s.height[i]=sections.get(i).getHeight();
            s.color[i]=Assets.rgba(sections.get(i).getColor());
        }
    }

    @Override public boolean item(int index,ItemMesh mesh) {
        var fire=(CampfireBlockEntity)current;
        var stack=fire.getItems().get(index);
        if (stack.isEmpty()) {
            mesh.reset();
            return true;
        }
        int seed=(int)fire.getBlockPos().asLong()+index;
        var model=game.getItemRenderer().getModel(stack,level,null,seed);
        if (items.fixed(stack,model,mesh)) return true;
        borrowedStack=stack;
        borrowedModel=model;
        return false;
    }

    @Override public void itemExtension(State s,Matrix4fc base,Matrix4fc transform) {
        try {
            MultiBufferSource output=output(s,base);
            pose.setIdentity();
            pose.mulPose(temp.set(transform));
            game.getItemRenderer().render(borrowedStack,ItemDisplayContext.FIXED,false,pose,output,
                    s.light,OverlayTexture.NO_OVERLAY,borrowedModel);
            if (!pose.clear()) throw new IllegalStateException("Unbalanced campfire item pose");
        } finally {
            borrowedStack=null;
            borrowedModel=null;
        }
    }

    private MultiBufferSource output(State s,Matrix4fc transform) {
        pose.setIdentity();
        pose.mulPose(temp.set(transform));
        MultiBufferSource normal=buffers.bufferSource(), output=normal;
        if (s.damageTexture!=0) {
            var source=buffers.crumblingBufferSource().getBuffer(ModelBakery.DESTROY_TYPES.get(stage));
            var decal=new SheetedDecalTextureGenerator(source,pose.last(),1);
            output=type -> type.affectsCrumbling()?VertexMultiConsumer.create(decal,normal.getBuffer(type)):normal.getBuffer(type);
        }
        return output;
    }

    @Override public void extension(State s,Matrix4fc transform) {
        MultiBufferSource output=output(s,transform);
        renderer.render(current,tick,pose,output,s.light,OverlayTexture.NO_OVERLAY);
        if (!pose.clear()) throw new IllegalStateException("Unbalanced block entity pose");
    }
}
