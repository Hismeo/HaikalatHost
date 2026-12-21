package com.haikalat.host.minecraft.neoforge.stage;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.neoforged.bus.EventBus;
import net.neoforged.bus.api.BusBuilder;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LayerDeliveryTest {
    @Test void registrationAndCancellationApplyAtTheNextBoundary() throws Throwable {
        var bus = (EventBus)BusBuilder.builder().build();
        var delivery = new StageDelivery(bus);
        assertTrue(delivery.finishLayer(new RenderGuiLayerEvent.Pre(null, null, null, null)));
        var calls = new AtomicInteger();
        Consumer<RenderGuiLayerEvent.Pre> cancel = event -> {
            calls.incrementAndGet();
            event.setCanceled(true);
        };
        bus.addListener(RenderGuiLayerEvent.Pre.class, cancel);
        var next = new RenderGuiLayerEvent.Pre(null, null, null, null);
        assertFalse(delivery.finishLayer(next));
        assertEquals(0, calls.get());
        assertTrue(bus.post(next).isCanceled());
        assertEquals(1, calls.get());
        assertTrue(delivery.finishLayer(new RenderGuiLayerEvent.Post(null, null, null, null)));
        bus.unregister(cancel);
        assertTrue(delivery.finishLayer(new RenderGuiLayerEvent.Pre(null, null, null, null)));
    }

    @Test void postRegistrationDuringLayerRestoresNativeDelivery() throws Throwable {
        var bus = (EventBus)BusBuilder.builder().build();
        var delivery = new StageDelivery(bus);
        assertTrue(delivery.finishLayer(new RenderGuiLayerEvent.Pre(null, null, null, null)));
        var calls = new AtomicInteger();
        bus.addListener(RenderGuiLayerEvent.Post.class, event -> calls.incrementAndGet());
        var post = new RenderGuiLayerEvent.Post(null, null, null, null);
        assertFalse(delivery.finishLayer(post));
        bus.post(post);
        assertEquals(1, calls.get());
    }
}
