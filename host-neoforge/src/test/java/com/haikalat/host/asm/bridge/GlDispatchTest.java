package com.haikalat.host.asm.bridge;

import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.interop.ExternalDraw;
import com.haikalat.host.renderer.api.interop.Target;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GlDispatchTest {
    static class Trace implements ExternalDraw {
        int exits,finishes;
        public void beforeRealGl() { exits++; }
        public boolean recordArrays(int mode,int first,int count) { return fail(); }
        public void finish() { finishes++; }
    }

    @Test void unknownListenerNeedsNoGlContextAndGetsThePrefixFirst() {
        var trace=new Trace();
        try (var scope=GlDispatch.event(StageHooks.Stage.SOLID,false,new Target(1,2,3,32,32,1),trace,false)) {
            assertTrue(scope.physical());
            assertEquals(1,trace.exits);
            assertEquals(0,scope.dirtyTextures());
            assertFalse(scope.defer((stage,separate) -> fail("Do not retain state on a direct call")));
            scope.finish();
        }
        assertEquals(1,trace.exits);
        assertEquals(0,trace.finishes);
    }

    @Test void unboundTargetCannotEnableTranslation() {
        var trace=new Trace();
        try (var scope=GlDispatch.event(StageHooks.Stage.WEATHER,true,new Target(-1,-1,-1,0,0,0),trace,true)) {
            assertTrue(scope.physical());
            assertEquals(1,trace.exits);
        }
    }
}
