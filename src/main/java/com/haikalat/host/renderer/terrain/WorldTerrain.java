package com.haikalat.host.renderer.terrain;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.SectionPos;

/** The owning LevelRenderer retains its sorted camera position even across compatibility draws. */
public interface WorldTerrain {
    ObjectArrayList<RenderSection> haikalatHost$visibleSections();
    double haikalatHost$oldX();
    double haikalatHost$oldY();
    double haikalatHost$oldZ();
    void haikalatHost$setOld(double x, double y, double z);

    /** Requests advance in visible order, even though translucent draws run in reverse. */
    static void resort(WorldTerrain level, SectionRenderDispatcher dispatcher, ObjectArrayList<RenderSection> visible,
                       double x, double y, double z) {
        double oldX = level.haikalatHost$oldX(), oldY = level.haikalatHost$oldY(), oldZ = level.haikalatHost$oldZ();
        double dx = x - oldX, dy = y - oldY, dz = z - oldZ;
        if (!(dx * dx + dy * dy + dz * dz > 1.0)) return;
        int sx = SectionPos.posToSectionCoord(x), sy = SectionPos.posToSectionCoord(y), sz = SectionPos.posToSectionCoord(z);
        boolean moved = sx != SectionPos.posToSectionCoord(oldX)
                || sy != SectionPos.posToSectionCoord(oldY) || sz != SectionPos.posToSectionCoord(oldZ);
        level.haikalatHost$setOld(x, y, z);
        var type = RenderType.translucent();
        int accepted = 0;
        for (int i = 0; i < visible.size() && accepted < 15; i++) {
            RenderSection section = visible.get(i);
            if ((moved || section.isAxisAlignedWith(sx, sy, sz)) && section.resortTransparency(type, dispatcher)) accepted++;
        }
    }
}
