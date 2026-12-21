package com.haikalat.host.minecraft.neoforge.stage;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.neoforged.bus.EventBus;
import net.neoforged.bus.api.BusBuilder;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LivingDeliveryTest {
    @SuppressWarnings({"rawtypes","unchecked"})
    @Test void observersOfEitherEventRequireTheFullPoseAndNormalDispatch() throws Throwable {
        var bus=(EventBus)BusBuilder.builder().build();
        var delivery=new StageDelivery(bus);
        var name=new RenderNameTagEvent(null,null,null,null,null,0,0);
        var after=new RenderLivingEvent.Post(null,null,0,null,null,0);
        assertTrue(delivery.finishLiving(name,after));
        var calls=new AtomicInteger();
        Consumer<RenderNameTagEvent> label=event -> calls.incrementAndGet();
        bus.addListener(RenderNameTagEvent.class,label);
        assertFalse(delivery.finishLiving(name,after));
        assertEquals(0,calls.get());
        bus.post(name);
        assertEquals(1,calls.get());
        bus.unregister(label);
        assertTrue(delivery.finishLiving(name,after));
        Consumer<RenderLivingEvent.Post> listener=event -> calls.incrementAndGet();
        bus.addListener(RenderLivingEvent.Post.class,listener);
        assertFalse(delivery.finishLiving(name,after));
        assertEquals(1,calls.get());
        bus.post(after);
        assertEquals(2,calls.get());
        bus.unregister(listener);
        bus.addListener(RenderLivingEvent.Pre.class,event -> calls.incrementAndGet());
        assertFalse(delivery.finishLiving(name,after));
        assertEquals(2,calls.get());
    }
}
