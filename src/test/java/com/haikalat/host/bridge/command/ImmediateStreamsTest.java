package com.haikalat.host.bridge.command;

import com.haikalat.host.bridge.command.ImmediateStreams.Format;
import com.haikalat.host.bridge.command.ImmediateStreams.Layer;
import org.junit.jupiter.api.Test;

import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ImmediateStreamsTest {
    private static final Layer ENTITY = new Layer(Format.NEW_ENTITY, true, true);
    private static final Layer ITEM = new Layer(Format.NEW_ENTITY, true, true);
    private static final Layer PARTICLE = new Layer(Format.PARTICLE, true, false);
    private static final Layer HUD = new Layer(Format.POSITION_COLOR, false, false);
    private final ArrayList<Layer> order = new ArrayList<>();
    private final ArrayList<byte[]> payloads = new ArrayList<>();
    private final ByteBuffer input = ByteBuffer.allocate(512);
    private final ImmediateStreams source = ImmediateStreams.open(false, 288, (layer, data) -> {
        assertTrue(data.isReadOnly() && data.isDirect());
        order.add(layer);
        payloads.add(copy(data));
    }, new Layer[]{ENTITY, ITEM}, new Layer[]{PARTICLE, HUD});

    ImmediateStreamsTest() {
        for (int i = 0; i < input.limit(); i++) input.put(i, (byte) (61 * i + 7));
    }

    private static byte[] copy(ByteBuffer bytes) {
        byte[] result = new byte[bytes.remaining()];
        bytes.get(result);
        return result;
    }

    @Test
    void sharedSwitchThenSharedTailThenFixedRegistrationOrder() {
        source.getBuffer(ITEM).quad(input, 0);
        var entity = source.getBuffer(ENTITY);
        entity.quad(input, 3);
        var particle = source.getBuffer(PARTICLE);
        particle.quad(input, 5);
        assertSame(entity, source.getBuffer(ENTITY));
        for (int i = 0; i < 4; i++) entity.vertex(input, 147 + i * 36);
        assertTrue(order.isEmpty());
        source.getBuffer(HUD).quad(input, 7);
        assertSame(PARTICLE, order.getFirst());
        source.endBatch(PARTICLE); // An unrelated explicit drain must leave HUD active.
        assertEquals(1, order.size());
        source.endBatch();
        assertEquals(4, order.size());
        assertSame(HUD, order.get(1));
        assertSame(ENTITY, order.get(2));
        assertSame(ITEM, order.get(3)); // Same format and flags, distinct identities.
        assertArrayEquals(copy(input.slice(5, 112)), payloads.get(0));
        assertArrayEquals(copy(input.slice(7, 64)), payloads.get(1));
        assertArrayEquals(copy(input.slice(3, 288)), payloads.get(2));
        assertArrayEquals(copy(input.slice(0, 144)), payloads.get(3));
        assertEquals(0, input.position());
        source.endBatch();
        assertEquals(4, order.size());
    }

    @Test
    void nonConsolidatingAcquisitionEndsOnlyThePreviousBatch() {
        var fixed = source.getBuffer(ENTITY);
        fixed.quad(input, 1);
        var hud = source.getBuffer(HUD);
        hud.quad(input, 4);
        assertNotSame(hud, source.getBuffer(HUD));
        assertThrows(IllegalStateException.class, () -> hud.quad(input, 0));
        source.endLastBatch(); // empty second HUD
        assertEquals(1, order.size());
        assertSame(HUD, order.getFirst());
        source.endBatch(ENTITY);
        assertSame(ENTITY, order.getLast());
        assertThrows(IllegalStateException.class, () -> fixed.quad(input, 0));
    }

    @Test
    void invalidOrOversizeWritesDoNotSplitOrSubmitPartialData() {
        var writer = source.getBuffer(PARTICLE);
        writer.vertex(input, 0);
        assertThrows(IllegalStateException.class, () -> writer.quad(input, 0));
        assertThrows(IllegalStateException.class, source::endLastBatch);
        for (int i = 1; i < 4; i++) writer.vertex(input, i * 28);
        assertThrows(IndexOutOfBoundsException.class, () -> writer.quad(input, 480));
        writer.quad(input, 112);
        assertThrows(BufferOverflowException.class, () -> writer.quad(input, 224));
        assertTrue(order.isEmpty());
        source.endLastBatch();
        assertArrayEquals(copy(input.slice(0, 224)), payloads.getFirst());
    }

    @Test
    void foreignStreamsAndOwnershipConflictsCannotFlushTheCurrentBatch() {
        assertNull(ImmediateStreams.open(true, 256, (layer, bytes) -> fail(), new Layer[0], new Layer[]{HUD}));
        source.getBuffer(PARTICLE).quad(input, 0);
        assertThrows(IllegalArgumentException.class, () -> source.getBuffer(new Layer(Format.PARTICLE, true, false)));
        CompletableFuture.runAsync(() -> assertThrows(IllegalStateException.class, source::endBatch)).join();
        assertTrue(order.isEmpty());
        source.endBatch();
        assertEquals(1, order.size());
    }

    @Test
    void failedSubmissionCannotReenterOrReplay() {
        var holder = new ImmediateStreams[1];
        holder[0] = ImmediateStreams.open(false, 128, (layer, bytes) -> {
            order.add(layer);
            assertThrows(IllegalStateException.class, () -> holder[0].getBuffer(HUD));
            throw new IllegalArgumentException("submission failed");
        }, new Layer[0], new Layer[]{HUD});
        holder[0].getBuffer(HUD).quad(input, 0);
        assertThrows(IllegalArgumentException.class, holder[0]::endBatch);
        assertThrows(IllegalStateException.class, holder[0]::endBatch);
        assertEquals(1, order.size());
    }
}
