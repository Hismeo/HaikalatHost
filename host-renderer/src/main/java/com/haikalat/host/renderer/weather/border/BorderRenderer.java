package com.haikalat.host.renderer.weather.border;

import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.WeatherInput.Border;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.resource.mesh.GeometryBuffer;
import com.haikalat.host.renderer.resource.material.Style;
import com.haikalat.host.renderer.scene.Color;

public final class BorderRenderer {
    public void collect(GeometryBuffer geometry, FrameInput f, Border border, boolean separate) {
        if (border == null) return;
        double range = f.radius() * 16.0;
        double west = border.minX() - f.x(), east = border.maxX() - f.x();
        double north = border.minZ() - f.z(), south = border.maxZ() - f.z();
        double distance = Math.min(Math.min(-west, east), Math.min(-north, south));
        if (distance >= range) return;
        int color = Color.rgb(border.rgb());
        float opacity = (float)Math.min(1.0, Math.pow(1 - distance/range, 4));
        float t = (border.timeMillis() % 3000) / 3000f;
        double x0 = Math.max(Math.floor(f.x() - range), border.minX());
        double x1 = Math.min(Math.ceil(f.x() + range), border.maxX());
        double z0 = Math.max(Math.floor(f.z() - range), border.minZ());
        double z1 = Math.min(Math.ceil(f.z() + range), border.maxZ());
        float h = f.distance() * 4;
        float offset = -(float)(f.y() * .5 - Math.floor(f.y() * .5));
        geometry.batch(separate ? Slot.WEATHER : Slot.MAIN, separate ? Style.BORDER_DEPTH : Style.BORDER,
                border.texture(), Fog.NONE, opacity);
        if (east < range) wall(geometry, true, (float)east, z0, z1, f.z(), h, color, t, offset, -1);
        if (-west < range) wall(geometry, true, (float)west, z0, z1, f.z(), h, color, t, offset, 1);
        if (south < range) wall(geometry, false, (float)south, x0, x1, f.x(), h, color, t, offset, 1);
        if (-north < range) wall(geometry, false, (float)north, x0, x1, f.x(), h, color, t, offset, -1);
    }

    private static void wall(GeometryBuffer g, boolean alongZ, float edge, double begin, double end,
                             double eye, float h, int color, float t, float v, int direction) {
        // Subdivide at block intervals. On one very wide triangle the nearest-filtered stripes
        // shift by a texel at oblique angles. All spans still share a single draw.
        float u = ((int)Math.floor(begin) & 1) * .5f;
        float bottom = t + (v+h), top = t+v;
        for (double p=begin; p<end; p++, u+=.5f) {
            double width = Math.min(1, end-p);
            float a=(float)(p-eye), b=(float)(p+width-eye);
            float x0=alongZ?edge:a, z0=alongZ?a:edge;
            float x1=alongZ?edge:b, z1=alongZ?b:edge;
            float du=(float)width*.5f;
            float left=t+direction*u, right=direction>0?t+du+u:t-(du+u);
            g.vertex(x0,-h,z0,color,left,bottom,0);
            g.vertex(x1,-h,z1,color,right,bottom,0);
            g.vertex(x1,h,z1,color,right,top,0);
            g.vertex(x0,h,z0,color,left,top,0);
        }
    }
}
