package com.haikalat.host.renderer.world;

import static com.haikalat.host.renderer.world.WorldPass.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorldLayoutTest {
    private static final class Stub implements WorldLayout.View {
        final List<WorldPass> order = new ArrayList<>();
        boolean separate;
        boolean switchQuality;
        WorldPass failAt;

        public void issue(WorldPass p) {
            assertFalse(order.contains(p), "Duplicate stage " + p);
            order.add(p);
            if (p == BLOCK_ENTITIES && switchQuality) separate = !separate;
            if (p == failAt) throw new IllegalStateException(p.name());
        }

        public boolean separate() {
            assertEquals(OVERLAYS, order.getLast());
            return separate;
        }
    }

    @Test void mainTargetUsesAllStagesInOrder() {
        var stub = new Stub();
        WorldLayout.render(stub);
        assertEquals(List.of(WorldPass.values()), stub.order);
    }

    @Test void rechecksTransparencyAfterCallbacks() {
        var stub = new Stub();
        stub.switchQuality = true;
        WorldLayout.render(stub);
        assertEquals(List.of(PREPARE,SKY,VISIBILITY,BUILD,SOLID,MIPPED,CUTOUT,ENTITIES,BLOCK_ENTITIES,DAMAGE,
                OVERLAYS,FLUSH,TRANSLUCENT,TRIPWIRE,PARTICLES,CLOUDS,WEATHER,DEBUG),stub.order);
        stub.order.clear();
        WorldLayout.render(stub);
        assertEquals(List.of(WorldPass.values()), stub.order);
    }

    @Test void failedStageDoesNotReplayOrContinue() {
        for (var p : WorldPass.values()) {
            var stub = new Stub();
            stub.failAt = p;
            assertThrows(IllegalStateException.class, () -> WorldLayout.render(stub));
            assertEquals(p, stub.order.getLast());
            assertEquals(p.ordinal()+1,stub.order.size());
        }
    }
}
