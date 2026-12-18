package com.haikalat.host.minecraft.neoforge.stage;

import com.haikalat.host.minecraft.access.HostLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.neoforge.event.level.ChunkEvent;

public final class ChunkEvents {
    public static void unload(ChunkEvent.Unload event) {
        if (!(event.getLevel() instanceof ClientLevel level)) return;
        var game=Minecraft.getInstance();
        var pos=event.getChunk().getPos();
        game.execute(() -> {
            if (level==game.level && game.levelRenderer instanceof HostLevel view && view.host$engine()!=null)
                view.host$engine().unloaded(pos.x,pos.z);
        });
    }
    private ChunkEvents() {}
}
