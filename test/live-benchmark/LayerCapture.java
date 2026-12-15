package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Properties;

/** Ordered section identities, publication changes and stock layer occupancy during a real traversal. */
final class LayerCapture {
    private static final RenderType[] LAYERS = {RenderType.solid(), RenderType.cutoutMipped(),
            RenderType.cutout(), RenderType.translucent(), RenderType.tripwire()};
    private final IdentityHashMap<RenderSection, Entry> identities = new IdentityHashMap<>();
    private final ByteBuffer data = ByteBuffer.allocate(16 << 20).putInt(0x484c5231).putInt(0);
    private int frames, entries, publications;
    private boolean done;

    private static final class Entry {
        final int id;
        CompiledSection compilation;
        int stamp;
        Entry(int id) { this.id = id; }
    }

    void frame(LevelRenderer renderer) {
        if (done) return;
        var sections = ((VisibleSectionsAccessor) renderer).hostperf$visibleSections();
        if (frames == 512 || data.remaining() < 4 + sections.size() * 8) {
            identities.clear();
            done = true;
            return;
        }
        data.putInt(sections.size());
        for (var section : sections) {
            Entry entry = identities.computeIfAbsent(section, ignored -> new Entry(identities.size()));
            var mesh = section.getCompiled();
            if (entry.compilation != mesh) {
                entry.compilation = mesh;
                int flags = 0;
                if (mesh != CompiledSection.EMPTY && mesh != CompiledSection.UNCOMPILED) {
                    for (int i = 0; i < LAYERS.length; i++) if (!mesh.isEmpty(LAYERS[i])) flags |= 1 << i;
                }
                entry.stamp = (++publications << 5) | flags;
            }
            data.putInt(entry.id).putInt(entry.stamp);
        }
        entries += sections.size();
        frames++;
    }

    void save(Properties info) throws IOException {
        if (frames < 32 || entries < 1024) throw new IllegalStateException("Insufficient section input");
        data.putInt(4, frames);
        try (var stream = new FileOutputStream("layers.bin")) {
            stream.write(data.array(), 0, data.position());
        }
        info.setProperty("traverse.layer_frames", Integer.toString(frames));
        info.setProperty("traverse.layer_entries", Integer.toString(entries));
        info.setProperty("traverse.layer_publications", Integer.toString(publications));
    }
}
