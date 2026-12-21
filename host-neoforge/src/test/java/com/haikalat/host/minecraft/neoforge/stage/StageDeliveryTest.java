package com.haikalat.host.minecraft.neoforge.stage;

import net.neoforged.bus.GeneratedEventListener;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.EventListener;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StageDeliveryTest {
    private static EventListener append(StringBuilder order, char id) {
        return new GeneratedEventListener() {
            @Override public void invoke(Event event) { order.append(id); }
        };
    }

    @Test void anyUnknownListenerRequiresTheNativeDispatcherWithoutTheAdapter() {
        var live = new EventListener[3];
        assertNull(StageDelivery.guard(live, new boolean[]{true, true, false}, false));
        assertNull(StageDelivery.guard(live, new boolean[]{false, true, false}, false));
        assertNull(StageDelivery.guard(live, new boolean[]{true, true}, false));
        var empty = new EventListener[0];
        assertSame(empty, StageDelivery.guard(empty, new boolean[0], false));
    }

    @Test void dispatchUsesTheInspectedSnapshotInOrderAndPropagatesErrorsOnce() {
        var order = new StringBuilder();
        var failure = new RuntimeException();
        var first = append(order, 'A');
        var live = new EventListener[]{first, new GeneratedEventListener() {
            @Override public void invoke(Event event) { order.append('B'); throw failure; }
        }};
        var snapshot = StageDelivery.guard(live, new boolean[]{true, true}, false);
        assertSame(first, live[0]);
        live[0] = append(order, 'C');
        assertSame(failure, assertThrows(RuntimeException.class, () -> {
            for (var listener : snapshot) listener.invoke(null);
        }));
        assertEquals("AB", order.toString());
    }
}
