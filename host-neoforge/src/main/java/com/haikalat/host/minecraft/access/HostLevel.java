package com.haikalat.host.minecraft.access;

import com.haikalat.host.renderer.api.HostRenderer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.server.level.BlockDestructionProgress;
import java.util.SortedSet;

/** All nullable methods are valid during the vanilla compatibility path. */
public interface HostLevel {
    HostRenderer host$engine();
    Long2ObjectMap<SortedSet<BlockDestructionProgress>> host$destruction();
    void host$distance(int chunks);
    void host$counts(int rendered,int culled);
    boolean host$separate();
    boolean host$consumeOutline();
}
