package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.SectionBufferAccessor;
import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.TreeMap;

import static org.lwjgl.opengl.GL45C.*;

/** Independent DSA census. Include off-screen and reset VAOs, without invoking the Host adapter. */
final class VertexInventory {
    static final boolean TRAVEL = Boolean.getBoolean("hostperf.geometryInventory");
    private static final Path OUTPUT = Path.of("geometry-storage.csv");

    private VertexInventory() {}

    record Solid(int visible, int virtual, long privateBytes, long sharedBytes, long capacity) {}

    static Solid capture(Minecraft game, String label) {
        var renderer = (VisibleSectionsAccessor) game.levelRenderer;
        var visible = new IdentityHashMap<Object, Boolean>();
        for (var section : renderer.hostperf$visibleSections()) visible.put(section, Boolean.TRUE);
        var sections = renderer.hostperf$viewArea().sections;
        var ranges = new HashMap<Integer, TreeMap<Long, Long>>();
        var blocks = new HashMap<Integer, Integer>();
        var originals = new HashSet<Integer>();
        String[] names = {"solid", "cutout_mipped", "cutout", "translucent"};
        var layers = new RenderType[] {RenderType.solid(), RenderType.cutoutMipped(), RenderType.cutout(), RenderType.translucent()};
        var text = new StringBuilder();
        if (!Files.exists(OUTPUT)) {
            text.append("checkpoint,layer,slots,uploaded,virtual,private_bytes,shared_bytes,visible,visible_bytes,")
                    .append("visible_virtual,visible_shared_bytes,inactive_bytes,layer_blocks,linked_blocks,linked_capacity_bytes\n");
        }
        var rows = new String[layers.length];
        Solid solid = null;
        for (int l = 0; l < layers.length; l++) {
            var layer = layers[l];
            var sources = new HashSet<Integer>();
            int uploaded = 0, virtual = 0, seen = 0, visibleVirtual = 0;
            long dedicated = 0, shared = 0, visibleBytes = 0, visibleShared = 0, inactive = 0;
            for (var section : sections) {
                var buffer = section.getBuffer(layer);
                var source = (SectionBufferAccessor) buffer;
                int count = source.hostperf$indexCount();
                if (count == 0 && buffer.getFormat() == null) continue; // generated, never uploaded
                int id = source.hostperf$privateBuffer(), vao = source.hostperf$vao();
                require(count > 0 && count % 6 == 0 && buffer.getFormat() == DefaultVertexFormat.BLOCK
                        && glIsBuffer(id) && glIsVertexArray(vao) && originals.add(id), "unexpected stock section name or mesh");
                int bytes = Math.multiplyExact(count / 6, 128);
                int actual = glGetNamedBufferParameteri(id, GL_BUFFER_SIZE);
                int backing = glGetVertexArrayIndexedi(vao, 0, GL_VERTEX_BINDING_BUFFER);
                boolean redirected = backing != id;
                require(actual == (redirected ? 0 : bytes), "incorrect private vertex storage");
                uploaded++;
                dedicated += actual;
                boolean empty = section.getCompiled().isEmpty(layer);
                if (empty) inactive += bytes;
                if (!empty && visible.containsKey(section)) {
                    seen++;
                    visibleBytes += bytes;
                    if (redirected) {
                        visibleVirtual++;
                        visibleShared += bytes;
                    }
                }
                if (!redirected) continue;
                require(!layer.equals(RenderType.translucent()) && glIsBuffer(backing), "unsupported virtual source");
                virtual++;
                shared += bytes;
                sources.add(backing);
                int capacity = blocks.computeIfAbsent(backing, name -> glGetNamedBufferParameteri(name, GL_BUFFER_SIZE));
                long start = glGetVertexArrayIndexed64i(vao, 0, GL_VERTEX_BINDING_OFFSET);
                require(start >= 0 && start % 32 == 0 && start + bytes <= capacity, "out-of-range block offset");
                var spans = ranges.computeIfAbsent(backing, ignored -> new TreeMap<>());
                var previous = spans.floorEntry(start);
                var next = spans.ceilingKey(start);
                require((previous == null || previous.getValue() <= start) && (next == null || start + bytes <= next),
                        "overlap between live virtual ranges (possibly across layers)");
                spans.put(start, start + bytes);
                var format = buffer.getFormat();
                for (int i = 0; i < format.getElements().size(); i++) {
                    require(glGetVertexArrayIndexedi(vao, i, GL_VERTEX_BINDING_BUFFER) == backing
                            && glGetVertexArrayIndexedi(vao, i, GL_VERTEX_BINDING_STRIDE) == 32
                            && glGetVertexArrayIndexed64i(vao, i, GL_VERTEX_BINDING_OFFSET)
                            == start + format.getOffset(format.getElements().get(i)), "wrong redirected BLOCK attribute");
                }
            }
            if (l == 0) solid = new Solid(seen, visibleVirtual, visibleBytes - visibleShared, visibleShared,
                    sources.stream().mapToLong(blocks::get).sum());
            rows[l] = label + "," + names[l] + "," + sections.length + "," + uploaded + "," + virtual + ","
                    + dedicated + "," + shared + "," + seen + "," + visibleBytes + "," + visibleVirtual + ","
                    + visibleShared + "," + inactive + "," + sources.size();
        }
        for (int block : blocks.keySet()) require(!originals.contains(block), "Arena aliases a private VBO");
        long capacity = blocks.values().stream().mapToLong(Integer::longValue).sum();
        require(glGetError() == GL_NO_ERROR, "GL error during geometry census");
        for (var row : rows) text.append(row).append(',').append(blocks.size()).append(',').append(capacity).append('\n');
        try {
            Files.writeString(OUTPUT, text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        System.out.println("HOSTPERF GEOMETRY " + label + " " + System.currentTimeMillis());
        return solid;
    }

    private static void require(boolean success, String message) {
        if (!success) throw new IllegalStateException(message);
    }
}
