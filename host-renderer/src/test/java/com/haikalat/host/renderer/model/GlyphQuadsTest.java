package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.api.asset.GlyphRun;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Targets;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GlyphQuadsTest {
    private static final GlyphRun.Glyph A=glyph(1,false), B=glyph(1,true), WHITE=glyph(1,false);
    private static final int BACKGROUND=0x44000000;
    private static GlyphRun.Glyph glyph(int atlas,boolean intensity) {
        return new GlyphRun.Glyph(new Sprite(atlas,0,0,1,1),0,0,4,8,intensity);
    }

    @Test void glyphResolutionUsesOwnedKeysAndPreservesSpacingForEmptyGlyphs() {
        var source = new GlyphRun();
        source.backgroundKey = 9;
        source.width = 14;
        source.addKey(1, 0, 0, -1, 0, false);
        source.addKey(2, 4, 0, -1, 0, false);
        source.addKey(-1, 10, 0, 123, 1, true);
        var captured = new GlyphRun();
        captured.set(source);
        source.clear();
        source.addKey(4, 20, 0, -1, 0, false);
        var targets = new Targets() {
            public Target find(Target.Slot slot) { throw new AssertionError(); }
            public boolean separateTransparency() { throw new AssertionError(); }
            public boolean outlines() { throw new AssertionError(); }
            public GlyphRun.Glyph glyph(int key) {
                return switch (key) {
                    case 9 -> WHITE;
                    case 1 -> A;
                    case 2 -> null;
                    case -1 -> B;
                    default -> throw new AssertionError("Late lookup from the wrong page");
                };
            }
        };
        var line = new GlyphPlayback().resolve(captured, targets);
        assertEquals(14, line.width);
        assertSame(WHITE, line.background);
        assertEquals(2, line.size());
        assertSame(A, line.get(0).glyph);
        assertSame(B, line.get(1).glyph);
        assertEquals(10, line.get(1).x);
        assertTrue(line.get(1).italic);
        assertEquals(-1, captured.get(2).key);
    }

    @Test void cameraDistanceCanSortAnEffectBetweenLettersOnEitherSide() {
        var line=new GlyphRun();
        line.background=WHITE;
        line.add(A,0,0,-1,0,false);
        line.add(A,6,0,-1,0,false);
        line.width=10;
        var batch=new GlyphQuads();
        for (int side:new int[]{-1,1}) {
            var pose=new Matrix4f().translation(side*3,0,-7).scale(.025f,-.025f,.025f);
            assertEquals(3,batch.collect(pose,line,0,-5,0,.125f,BACKGROUND));
            assertEquals(3,batch.size());
            assertEquals(BACKGROUND,batch.get(1).color);
            assertTrue(batch.get(0).a.x*side>batch.get(2).a.x*side);
        }
    }

    @Test void sheetChangesEndTheBatchAndMissingBackgroundDoesNotReuseOldQuads() {
        var line=new GlyphRun();
        var batch=new GlyphQuads();
        var pose=new Matrix4f();
        line.background=WHITE;
        line.add(A,0,0,-1,0,false);
        line.add(B,6,0,-1,1,true);
        assertEquals(1,batch.collect(pose,line,0,0,0,1,BACKGROUND));
        assertEquals(1,batch.size());
        assertEquals(2,batch.collect(pose,line,1,0,0,1,BACKGROUND));
        assertEquals(2,batch.size());
        assertEquals(3,batch.collect(pose,line,2,0,0,1,BACKGROUND));
        assertEquals(1,batch.size());
        assertSame(WHITE.sprite(),batch.get(0).sprite);
        line.clear();
        assertNull(line.background);
        for (int i=0;i<360;i++) line.add(A,i,0,-1,0,false);
        assertEquals(360,batch.collect(pose,line,0,0,0,1,0));
        assertEquals(359,batch.get(0).a.x);
        line.clear();
        line.add(B,6,0,-1,0,false);
        assertEquals(1,batch.collect(pose,line,0,0,0,1,0));
        assertEquals(1,batch.size());
        assertSame(B.sprite(),batch.get(0).sprite);
    }
}
