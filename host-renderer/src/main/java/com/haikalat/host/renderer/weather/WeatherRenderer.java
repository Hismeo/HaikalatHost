package com.haikalat.host.renderer.weather;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.WeatherInput;
import com.haikalat.host.renderer.api.input.WeatherInput.Fall;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;

public final class WeatherRenderer {
    private static final int RADIUS=10, SIDE=2*RADIUS+1;
    private static final float[] DX=new float[SIDE*SIDE], DZ=new float[SIDE*SIDE];
    static {
        for (int z=-RADIUS;z<=RADIUS;z++) {
            for (int x=-RADIUS;x<=RADIUS;x++) {
                if (x==0 && z==0) continue;
                int i=(z+RADIUS)*SIDE+x+RADIUS;
                float length=(float)Math.sqrt(x*x+z*z);
                DX[i]=-z/length*.5f;
                DZ[i]= x/length*.5f;
            }
        }
    }
    private final int[] tops=new int[SIDE*SIDE];
    private WeatherNoise noise;

    public void collect(GeometryBuffer g, FrameInput f, WeatherInput input, float rain, Fog fog, boolean separate) {
        if (rain <= 0) return;
        if (noise==null) noise=new WeatherNoise();
        int radius=input.fancy() ? RADIUS : 5;
        int side=2*radius+1;
        int cx = (int)Math.floor(f.x()), cy = (int)Math.floor(f.y()), cz = (int)Math.floor(f.z());
        input.heights(cx-radius,cz-radius,side,tops);
        Slot slot=separate ? Slot.WEATHER : Slot.MAIN;
        Style style=separate ? Style.RAIN_DEPTH : Style.RAIN;
        int rainTexture=-1,snowTexture=-1;
        Fall active=Fall.NONE;
        float time=f.time(), tick=f.tick();
        float scroll=-((f.ticks()&511)+tick)/512f;
        int phase=f.ticks()&131071;
        int top=cy+radius;
        float y1=(float)(top-f.y());
        boolean instances=g.gpuWeather();
        for (int z = cz - radius; z <= cz + radius; z++) {
            int row=(z-cz+radius)*side, sz=z*z*418711+z*13761;
            for (int x = cx - radius; x <= cx + radius; x++) {
                if (x == cx && z == cz) continue;
                int blocking=tops[row+x-cx+radius], bottom=Math.max(cy-radius,blocking);
                if (bottom >= top) continue;
                Fall kind = input.fall(x,cy,z,bottom);
                if (kind == Fall.NONE) continue;
                boolean snow = kind == Fall.SNOW;
                if (active!=kind) {
                    if (snow && snowTexture<0) snowTexture=input.snowTexture();
                    if (!snow && rainTexture<0) rainTexture=input.rainTexture();
                    g.batch(slot,style,snow ? snowTexture : rainTexture,fog);
                    active=kind;
                }
                int angle=(z-cz+RADIUS)*SIDE+x-cx+RADIUS;
                double dx=DX[angle],dz=DZ[angle];
                int sx=x*x*3121+x*45238971;
                int key=noise.sample(x,z,sx^sz,snow);
                float u = 0, v, drift = 0;
                int light = input.light(x, Math.max(cy, blocking), z);
                if (snow) {
                    u=noise.snowU(key,time);
                    v=scroll;
                    drift=noise.snowV(key,time);
                    light = (((light >>> 16) * 3 + 240) / 4) << 16 | ((light & 65535) * 3 + 240) / 4;
                } else {
                    v=(-(phase+((sx+sz)&255)+tick)/32f*noise.rainSpeed(key))%32f;
                }
                double px = x + 0.5 - f.x(), pz = z + 0.5 - f.z();
                float radial = (float)Math.sqrt(px*px + pz*pz) / radius;
                float sq = radial*radial;
                int color = Color.alpha(-1, ((1 - sq) * (snow ? 0.3f : 0.5f) + 0.5f) * rain);
                float y0=(float)(bottom-f.y());
                float v0=bottom*.25f+v+drift, v1=top*.25f+v+drift;
                float x0=(float)(px-dx),z0=(float)(pz-dz),x1=(float)(px+dx),z1=(float)(pz+dz);
                if (instances) {
                    g.column(x0,z0,x1,z1,y1,y0,u,v0,u+1,v1,color,light);
                } else {
                    g.vertex(x0,y1,z0,color,u,v0,light);
                    g.vertex(x1,y1,z1,color,u+1,v0,light);
                    g.vertex(x1,y0,z1,color,u+1,v1,light);
                    g.vertex(x0,y0,z0,color,u,v1,light);
                }
            }
        }
    }
}
