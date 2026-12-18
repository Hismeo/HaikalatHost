package com.haikalat.host.renderer.runtime;

import com.haikalat.host.renderer.api.HostRenderer;
import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.graph.target.TargetSet;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class FrameCoordinatorTest {
    static class Surface implements Targets {
        Target main;
        Surface() { change(1); }
        void change(long epoch) { main = new Target(8,9,10,1280,720,epoch); }
        public Target find(Target.Slot slot) { return slot==Target.Slot.MAIN?main:null; }
        public boolean separateTransparency() { return false; }
        public boolean outlines() { return false; }
    }

    final FrameCoordinator coordinator = new FrameCoordinator();
    final Surface surface = new Surface();

    @Test void unloadedAndRecursiveViewsNeverStart() {
        surface.main=null;
        assertFalse(coordinator.begin(surface));
        assertEquals(0,coordinator.frame());
        surface.change(1);
        assertTrue(coordinator.begin(surface));
        assertFalse(coordinator.begin(surface));
        assertThrows(IllegalStateException.class,coordinator::invalidate);
        coordinator.end();
        assertEquals(1,coordinator.frame());
    }

    @Test void submissionFailureAllowsCleanupButNotReplay() {
        coordinator.begin(surface);
        coordinator.submitting();
        assertThrows(IllegalStateException.class,coordinator::submitting);
        coordinator.completed(false);
        assertThrows(IllegalStateException.class,coordinator::checkView);
        coordinator.end();
        assertTrue(coordinator.begin(surface));
    }

    @Test void pendingCommandsRejectReplacedTargets() {
        coordinator.begin(surface);
        surface.change(2);
        assertThrows(IllegalStateException.class,() -> coordinator.revalidate(true));
        coordinator.end();
        coordinator.begin(surface);
        surface.change(3);
        coordinator.revalidate(false);
        coordinator.checkView();
    }

    @Test void onlyAnIdenticalLeaseMayBeReused() {
        var set=new TargetSet();
        var first=set.borrow(surface,Target.Slot.MAIN);
        surface.change(1);
        assertSame(first,set.borrow(surface,Target.Slot.MAIN));
        surface.change(2);
        var second=set.borrow(surface,Target.Slot.MAIN);
        assertNotSame(first,second);
        surface.main=new Target(8,19,10,1280,720,2);
        assertNotSame(second,set.borrow(surface,Target.Slot.MAIN));
        assertThrows(IllegalStateException.class,() -> set.borrow(surface,Target.Slot.PARTICLES));
    }

    @Test void wrongThreadCannotTakeOwnership() {
        CompletableFuture.runAsync(() -> assertThrows(IllegalStateException.class,() -> coordinator.begin(surface))).join();
        assertFalse(coordinator.active());
    }

    @Test void reloadAndCloseBeforeFirstRenderNeedNoGraphicsContext() {
        try (var renderer=new HostRenderer(1,false)) {
            long first=renderer.generation();
            renderer.reload();
            assertEquals(first+1,renderer.generation());
            assertFalse(renderer.ready());
            assertFalse(renderer.compiled(0,0,0));
            assertEquals(0,renderer.stats().submissions());
            assertEquals(0,renderer.sectionSignature());
            renderer.close();
            renderer.close();
        }
    }
}
