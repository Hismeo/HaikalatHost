package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.SectionBufferAccessor;
import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;

import static org.lwjgl.opengl.GL45C.*;

/** Diagnostic only. Preserve actual opaque VAO order. Private VAOs do not reveal Host mirror offsets. */
final class BlockOrderCapture {
    private static final Path OUTPUT = Path.of("vertex-runs.bin");
    private final HashMap<Integer, Integer> blocks = new HashMap<>();

    void step(Minecraft game, int number, int total) {
        var sections = ((VisibleSectionsAccessor) game.levelRenderer).hostperf$visibleSections();
        var camera = game.gameRenderer.getMainCamera().getPosition();
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(OUTPUT,
                number == 1 ? StandardOpenOption.CREATE_NEW : StandardOpenOption.APPEND, StandardOpenOption.WRITE)))) {
            if (number == 1) {
                out.writeInt(0x48425231); // HBR1
                out.writeInt(total);
            }
            out.writeInt(number);
            out.writeDouble(camera.x);
            out.writeDouble(camera.y);
            out.writeDouble(camera.z);
            for (var layer : new RenderType[]{RenderType.solid(), RenderType.cutoutMipped(), RenderType.cutout()}) {
                for (var section : sections) {
                    if (section.getCompiled().isEmpty(layer)) continue;
                    var vbo = (SectionBufferAccessor) section.getBuffer(layer);
                    int vao = vbo.hostperf$vao();
                    int source = glGetVertexArrayIndexedi(vao, 0, GL_VERTEX_BINDING_BUFFER);
                    int count = vbo.hostperf$indexCount();
                    boolean shared = source != vbo.hostperf$privateBuffer();
                    long offset = glGetVertexArrayIndexed64i(vao, 0, GL_VERTEX_BINDING_OFFSET);
                    if (source <= 0 || offset < 0 || offset % 32 != 0 || count <= 0 || count % 6 != 0)
                        throw new IllegalStateException("Unexpected BLOCK view at step " + number);
                    var p = section.getOrigin();
                    out.writeInt(count);
                    out.writeInt(shared ? blocks.computeIfAbsent(source, ignored -> blocks.size()) : -1);
                    out.writeInt(Math.toIntExact(offset / 32));
                    out.writeInt(p.getX());
                    out.writeInt(p.getY());
                    out.writeInt(p.getZ());
                }
                out.writeInt(0);
            }
            if (glGetError() != GL_NO_ERROR) throw new IllegalStateException("GL error reading opaque VAOs");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
