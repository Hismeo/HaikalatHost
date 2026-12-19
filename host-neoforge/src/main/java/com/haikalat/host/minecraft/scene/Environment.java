package com.haikalat.host.minecraft.scene;

import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.renderer.api.input.SkyState;
import com.haikalat.host.renderer.api.input.WeatherInput;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.levelgen.Heightmap;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.joml.Vector4fc;

public final class Environment implements WeatherInput {
    private static final ResourceLocation SUN=id("sun"), MOON=id("moon_phases"), END=id("end_sky"),
            CLOUDS=id("clouds"), RAIN=id("rain"), SNOW=id("snow");
    private static final ResourceLocation BORDER=ResourceLocation.withDefaultNamespace("textures/misc/forcefield.png");
    private final Minecraft game;
    private final TextureKeys textures;
    private final ClientLevel level;
    private final BiomeColors colors=new BiomeColors();
    public static final class Colors {
        private final Vector3f sky = new Vector3f(), horizon = new Vector3f();
        private final Vector3f water = new Vector3f(), clouds = new Vector3f();
        private final Vector4f sunrise = new Vector4f();

        Vector4fc sunrise(float[] rgba) {
            return rgba == null ? null : sunrise.set(rgba[0], rgba[1], rgba[2], rgba[3]);
        }
    }
    private final BlockPos.MutableBlockPos cell=new BlockPos.MutableBlockPos();
    private int radius;
    private double cameraX,cameraZ;

    public Environment(Minecraft game, TextureKeys textures, ClientLevel level) {
        this.game = game;
        this.textures = textures;
        this.level = level;
    }
    private static ResourceLocation id(String name) { return ResourceLocation.withDefaultNamespace("textures/environment/"+name+".png"); }
    private int texture(ResourceLocation id) { return textures.key(id); }

    public SkyState sample(Camera camera, GameRenderer renderer, float tick, Colors page) {
        var sky = page.sky;
        var horizon = page.horizon;
        var water = page.water.zero();
        var clouds = page.clouds.zero();
        var eye=camera.getPosition();
        var effects=level.effects();
        var entity=camera.getEntity();
        var medium=switch(camera.getFluidInCamera()) {
            case WATER -> SkyState.Medium.WATER;
            case LAVA -> SkyState.Medium.LAVA;
            case POWDER_SNOW -> SkyState.Medium.POWDER_SNOW;
            default -> SkyState.Medium.AIR;
        };
        var kind=switch(effects.skyType()) {
            case NORMAL -> SkyState.Kind.NORMAL;
            case END -> SkyState.Kind.END;
            default -> SkyState.Kind.NONE;
        };
        float day=level.getTimeOfDay(tick);
        float brightness=Math.clamp(Mth.cos(day*Mth.TWO_PI)*2+.5f,0,1);
        float rain=level.getRainLevel(tick), thunder=level.getThunderLevel(tick);
        colors.sample(level,eye,brightness,sky,horizon);
        dim(sky,rain,.6f);
        dim(sky,thunder,.2f);
        if (level.getSkyFlashTime()>0) {
            float flash=.45f*Math.min(1,level.getSkyFlashTime()-tick);
            sky.mul(1-flash).add(.8f*flash,.8f*flash,flash);
        }
        boolean near=false;
        if (medium==SkyState.Medium.WATER) {
            var biome=level.getBiome(camera.getBlockPosition());
            int rgb=biome.value().getWaterFogColor();
            water.set(rgb>>16&255,rgb>>8&255,rgb&255).mul(1f/255);
            near=biome.is(BiomeTags.HAS_CLOSER_WATER_FOG);
        }
        var quality=switch(game.options.getCloudsType()) {
            case FAST -> SkyState.CloudQuality.FAST;
            case FANCY -> SkyState.CloudQuality.FANCY;
            default -> SkyState.CloudQuality.OFF;
        };
        if (quality!=SkyState.CloudQuality.OFF) {
            var c=level.getCloudColor(tick);
            clouds.set((float)c.x,(float)c.y,(float)c.z);
        }
        float blind=0,dark=0,vision=0;
        boolean resistant=false,hide=false;
        if (entity instanceof LivingEntity living) {
            var blindness=living.getEffect(MobEffects.BLINDNESS);
            var darkness=living.getEffect(MobEffects.DARKNESS);
            if (blindness!=null) blind=blindness.isInfiniteDuration()?1:Math.min(1,blindness.getDuration()/20f);
            if (darkness!=null) dark=darkness.getBlendFactor(living,tick);
            if (darkness==null && living.hasEffect(MobEffects.NIGHT_VISION)) vision=GameRenderer.getNightVisionScale(living,tick);
            hide=darkness!=null || blindness!=null;
            resistant=living.hasEffect(MobEffects.FIRE_RESISTANCE);
        }
        boolean foggy=effects.isFoggyAt(Mth.floor(eye.x),Mth.floor(eye.y)) || game.gui.getBossOverlay().shouldCreateWorldFog();
        return new SkyState(kind,medium,foggy,hide,Util.getMillis(),sky,horizon,water,clouds,effects.getCloudHeight(),quality,
                (float)(game.player.getEyePosition(tick).y-level.getLevelData().getHorizonHeight(level)),
                day,level.getSunAngle(tick),level.getStarBrightness(tick),page.sunrise(effects.getSunriseColor(day,tick)),level.getMoonPhase(),
                rain,thunder,renderer.getDarkenWorldAmount(tick),
                (float)(eye.y-level.getMinBuildHeight())*level.getLevelData().getClearColorScale(),vision,
                entity instanceof LocalPlayer local ? local.getWaterVision():1,entity.isSpectator(),resistant,near,
                blind,dark,camera.getLookVector().x,kind==SkyState.Kind.NORMAL?texture(SUN):0,
                kind==SkyState.Kind.NORMAL?texture(MOON):0,kind==SkyState.Kind.END?texture(END):0,
                quality!=SkyState.CloudQuality.OFF && Float.isFinite(effects.getCloudHeight())?texture(CLOUDS):0);
    }

    public void position(double x, double z, int radius) {
        cameraX = x;
        cameraZ = z;
        this.radius = radius;
    }

    private static void dim(Vector3f sky,float value,float scale) {
        if (value<=0) return;
        float gray=(sky.x*.3f+sky.y*.59f+sky.z*.11f)*scale;
        float keep=1-value*.75f;
        float cloud=gray*(1-keep);
        sky.mul(keep).add(cloud,cloud,cloud);
    }

    @Override public Border border() {
        var b=level.getWorldBorder();
        if (b.getDistanceToBorder(cameraX,cameraZ)>=radius*16) return null;
        return new Border(b.getMinX(),b.getMinZ(),b.getMaxX(),b.getMaxZ(),b.getStatus().getColor(),
                level.getMinBuildHeight(),level.getMaxBuildHeight(),texture(BORDER),Util.getMillis());
    }
    @Override public boolean fancy() { return Minecraft.useFancyGraphics(); }
    @Override public void heights(int x0,int z0,int side,int[] tops) {
        var type=Heightmap.Types.MOTION_BLOCKING;
        int endX=x0+side,endZ=z0+side;
        if (level.getClass()!=ClientLevel.class || x0< -30_000_000 || endX>30_000_000
                || z0< -30_000_000 || endZ>30_000_000) {
            for (int z=z0,i=0;z<endZ;z++)
                for (int x=x0;x<endX;x++) tops[i++]=level.getHeight(type,x,z);
            return;
        }
        // Read each live height map once per rectangle, retaining no chunks across passes.
        for (int z=z0;z<endZ;) {
            int nextZ=Math.min(endZ,(z|15)+1);
            for (int x=x0;x<endX;) {
                int nextX=Math.min(endX,(x|15)+1);
                var chunk=level.getChunk(x>>4,z>>4);
                for (int row=z;row<nextZ;row++) {
                    int i=(row-z0)*side+x-x0;
                    for (int col=x;col<nextX;col++) tops[i++]=chunk.getHeight(type,col&15,row&15)+1;
                }
                x=nextX;
            }
            z=nextZ;
        }
    }

    @Override public Fall fall(int x,int cameraY,int z,int bottom) {
        var biome=level.getBiome(cell.set(x,cameraY,z)).value();
        if (!biome.hasPrecipitation()) return Fall.NONE;
        return switch(biome.getPrecipitationAt(cell.setY(bottom))) {
            case RAIN -> Fall.RAIN;
            case SNOW -> Fall.SNOW;
            default -> Fall.NONE;
        };
    }
    @Override public int light(int x,int y,int z) {
        return PackedLight.read(level,cell.set(x,y,z));
    }
    @Override public int rainTexture() { return texture(RAIN); }
    @Override public int snowTexture() { return texture(SNOW); }
}
