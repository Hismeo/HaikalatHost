package com.haikalat.host.asm.coverage;

import com.haikalat.host.asm.bridge.Covered;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SubscribersTest {
    @Covered static class AlreadyMarked {}

    @Test void markerAloneCannotEnableLazyDispatch() {
        assertFalse(Subscribers.transformed(AlreadyMarked.class));
        assertFalse(Subscribers.transformed(SubscribersTest.class));
    }
}
