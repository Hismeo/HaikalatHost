package com.haikalat.host.minecraft.access;

import com.haikalat.host.renderer.api.HostRenderer;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.server.level.BlockDestructionProgress;
import org.joml.Matrix4f;
import java.util.SortedSet;

/** All nullable methods are valid during the vanilla compatibility path. */
public interface HostLevel {
    HostRenderer host$engine();
    Long2ObjectMap<SortedSet<BlockDestructionProgress>> host$destruction();
    void host$distance(int chunks);
    void host$counts(int rendered,int culled);
    boolean host$separate();
    boolean host$consumeOutline();
    // The loader supplies direct calls only when both original GeckoLib hooks
    // and the untouched body between them have been verified.
    default void host$beginGeckoWorld(DeltaTracker delta,boolean selection,Camera camera,GameRenderer renderer,
                                      LightTexture light,Matrix4f view,Matrix4f projection) {}
    default void host$endGeckoWorld(DeltaTracker delta,boolean selection,Camera camera,GameRenderer renderer,
                                    LightTexture light,Matrix4f view,Matrix4f projection) {}
}
