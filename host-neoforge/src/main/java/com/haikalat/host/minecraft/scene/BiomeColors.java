package com.haikalat.host.minecraft.scene;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.util.Mth;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/** A shared 6³ Gaussian neighborhood for horizon and sky. Reuse biome samples across sub-tick frames. */
final class BiomeColors {
    private static final double[] WEIGHT={0,1,4,6,4,1,0};
    private final int[] sky=new int[216];
    private final Vec3[] fog=new Vec3[216];
    private final Object[] palettes=new Object[27];
    private final Vector3f lastSky=new Vector3f(), lastHorizon=new Vector3f();
    private double lastX,lastY,lastZ;
    private float lastDaylight;
    private DimensionSpecialEffects lastEffects;
    private int x0,y0,z0;
    private long sampleTick=Long.MIN_VALUE;

    void sample(ClientLevel level, Vec3 eye, float daylight,Vector3f tint,Vector3f horizon) {
        double px=(eye.x-2)*.25,py=(eye.y-2)*.25,pz=(eye.z-2)*.25;
        int x=Mth.floor(px),y=Mth.floor(py),z=Mth.floor(pz);
        boolean changed=paletteChanges(level,x,y,z);
        var effects=level.effects();
        if (changed || sampleTick!=level.getGameTime() || x!=x0 || y!=y0 || z!=z0) {
            sampleTick=level.getGameTime();
            x0=x; y0=y; z0=z;
            var source=level.getBiomeManager();
            int index=0;
            for (int a=x-2;a<=x+3;a++) for (int b=y-2;b<=y+3;b++) for (int c=z-2;c<=z+3;c++) {
                var biome=source.getNoiseBiomeAtQuart(a,b,c).value();
                sky[index]=biome.getSkyColor();
                int rgb=biome.getFogColor();
                fog[index]=index>0 && fog[index-1]!=null && rgb==lastColor?fog[index-1]:Vec3.fromRGB24(rgb);
                lastColor=rgb;
                index++;
            }
        } else if (lastEffects==effects && lastDaylight==daylight
                && lastX==px && lastY==py && lastZ==pz) {
            tint.set(lastSky);
            horizon.set(lastHorizon);
            return;
        }
        double r=0,g=0,b=0,hr=0,hg=0,hb=0,sum=0;
        int index=0;
        Vec3 previous=null,adjusted=null;
        for (int i=0;i<6;i++) {
            double wx=Mth.lerp(px-x,WEIGHT[i+1],WEIGHT[i]);
            for (int j=0;j<6;j++) {
                double wxy=wx*Mth.lerp(py-y,WEIGHT[j+1],WEIGHT[j]);
                for (int k=0;k<6;k++,index++) {
                    double w=wxy*Mth.lerp(pz-z,WEIGHT[k+1],WEIGHT[k]);
                    int rgb=sky[index];
                    r+=(rgb>>16&255)*w;
                    g+=(rgb>>8&255)*w;
                    b+=(rgb&255)*w;
                    if (previous!=fog[index]) {
                        previous=fog[index];
                        adjusted=effects.getBrightnessDependentFogColor(previous,daylight);
                    }
                    hr+=adjusted.x*w;
                    hg+=adjusted.y*w;
                    hb+=adjusted.z*w;
                    sum+=w;
                }
            }
        }
        // The game rounds the blended biome color to floats before applying daylight.
        // Combining the two multipliers shifts one channel at the edge of the sky fog.
        double scale=1.0/(255*sum);
        tint.set((float)(r*scale),(float)(g*scale),(float)(b*scale)).mul(daylight);
        horizon.set((float)(hr/sum),(float)(hg/sum),(float)(hb/sum));
        var type=effects.getClass();
        if (type==DimensionSpecialEffects.OverworldEffects.class || type==DimensionSpecialEffects.NetherEffects.class
                || type==DimensionSpecialEffects.EndEffects.class) {
            lastEffects=effects;
            lastX=px; lastY=py; lastZ=pz;
            lastDaylight=daylight;
            lastSky.set(tint);
            lastHorizon.set(horizon);
        } else lastEffects=null;
    }

    // Network chunks and biome packets can change the neighborhood while the world clock is
    // paused. In 1.21.1 the client replaces biome palettes instead of mutating them in place.
    private boolean paletteChanges(ClientLevel level,int x,int y,int z) {
        int used=0;
        boolean changed=false;
        for (int cx=(x-2)>>2;cx<=(x+3)>>2;cx++) for (int cz=(z-2)>>2;cz<=(z+3)>>2;cz++) {
            var chunk=level.getChunk(cx,cz,ChunkStatus.BIOMES,false);
            for (int cy=(y-2)>>2;cy<=(y+3)>>2;cy++) {
                int sy=Math.clamp(cy-level.getMinSection(),0,level.getSectionsCount()-1);
                Object palette=chunk==null ? null : chunk.getSection(sy).getBiomes();
                changed |= palettes[used]!=palette;
                palettes[used++]=palette;
            }
        }
        return changed;
    }

    private int lastColor;
}
