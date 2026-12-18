package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import java.util.Random;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SightLinesTest {
    @Test void sharedCornersAgreeWithIndependentMarchAcrossShiftsAndNewFloods() {
        var lines = new SightLines();
        var store = new SectionStore(slice -> fail());
        var chunks = new Inputs() { public boolean loaded(int x, int z) { return true; } };
        var random = new Random(714);
        int stamp = 0;
        int shift = 0;
        for (var height : new double[]{-110, -40, 78.9, 78.9, 78.9, 361}) {
            shift += 16;
            double z = height==78.9 ? 31.875-shift : 31.999;
            var f = new FrameInput(-36.25+shift, height, z, 0, 0, 192, 12, -4, 20, true,
                    new Matrix4f(), new Matrix4f(), new Quaternionf(), 1, 2, true, false);
            store.synchronize(f, chunks);
            for (int pass = 0; pass < 3; pass++) {
                stamp++;
                lines.begin(f);
                for (int i = 0; i < 9000; i++) {
                    var cell = store.find(f.sectionX()+random.nextInt(-12,13), random.nextInt(-4,20),
                            f.sectionZ()+random.nextInt(-12,13));
                    lines.visit(cell);
                    cell.visit = stamp;
                    int cx = f.sectionX(), cy = f.sectionY(), cz = f.sectionZ();
                    int exits = 0, expected = 0;
                    for (Face face : Face.values()) {
                        if ((cell.x-cx)*face.x + (cell.y-cy)*face.y + (cell.z-cz)*face.z < 0) continue;
                        var target = store.find(cell.x+face.x, cell.y+face.y, cell.z+face.z);
                        if (target == null) continue;
                        exits |= face.bit;
                        if (reference(store, f, target, face, stamp)) expected |= face.bit;
                    }
                    int subset = random.nextInt(64) & exits;
                    assertEquals(expected, lines.outgoing(cell, exits, cx, cy, cz));
                    assertEquals(expected & subset, lines.outgoing(cell, subset, cx, cy, cz));
                }
            }
        }
    }

    private static int corner(int at, int eye, boolean axial) {
        return at*16 + ((axial ? eye < at : eye >= at) ? 0 : 16);
    }

    private static boolean reference(SectionStore store, FrameInput f, Section s, Face side, int stamp) {
        double x = corner(s.x, f.sectionX(), side.x != 0), y = corner(s.y, f.sectionY(), side.y != 0);
        double z = corner(s.z, f.sectionZ(), side.z != 0);
        double dx = f.x()-x, dy = f.y()-y, dz = f.z()-z;
        double length = Math.sqrt(dx*dx + dy*dy + dz*dz);
        if (length <= 60) return true;
        double step = 28 / length;
        for (; length > 60; length -= 28) {
            x += dx*step;
            y += dy*step;
            z += dz*step;
            if (y < f.minSection()*16 || y > f.maxSection()*16) break;
            var sample = store.find((int)Math.floor(x/16), (int)Math.floor(y/16), (int)Math.floor(z/16));
            if (sample == null || sample.visit != stamp) return false;
        }
        return true;
    }
}
