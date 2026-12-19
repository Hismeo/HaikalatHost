package com.haikalat.host.renderer.api.frame;

import java.util.function.Supplier;

/**
 * Two owner-thread CPU pages. A ticket identifies a single use of a page, even after cancellation.
 * Only the producer can write, and publication never replaces an unread frame. A synchronous
 * callback may split a frame into multiple collect/consume intervals on the same page.
 */
public final class CpuFrames<T> {
    private enum State { FREE, WRITING, READY, READING }

    private static final class Page<T> {
        final T data;
        long ticket;
        State state = State.FREE;

        Page(T data) { this.data = data; }
    }

    private final Thread owner = Thread.currentThread();
    private final Page<T> first, second;
    private long sequence;
    private int next;

    public CpuFrames(Supplier<T> factory) {
        first = new Page<>(factory.get());
        second = new Page<>(factory.get());
        if (first.data == null || second.data == null || first.data == second.data)
            throw new IllegalArgumentException("CPU pages need distinct storage");
    }

    public long acquire() {
        checkThread();
        int index = page(next).state == State.FREE ? next : next ^ 1;
        var page = page(index);
        if (page.state != State.FREE) throw new IllegalStateException("Both CPU pages are in use");
        page.ticket = (++sequence << 1) | index;
        page.state = State.WRITING;
        next = index ^ 1;
        return page.ticket;
    }

    public T write(long ticket) { return require(ticket, State.WRITING).data; }

    public void publish(long ticket) { require(ticket, State.WRITING).state = State.READY; }

    public T read(long ticket) {
        var page = require(ticket, State.READY);
        page.state = State.READING;
        return page.data;
    }

    /** The previous interval has been completely consumed before any dependent data is sampled. */
    public T resume(long ticket) {
        var page = require(ticket, State.READING);
        page.state = State.WRITING;
        return page.data;
    }

    /** Also cancels a partial collection or a failed draw. */
    public void release(long ticket) {
        var page = checked(ticket);
        page.state = State.FREE;
    }

    public static int index(long ticket) { return (int) ticket & 1; }

    private Page<T> page(int index) { return index == 0 ? first : second; }

    private Page<T> checked(long ticket) {
        checkThread();
        var page = page(index(ticket));
        if (page.ticket != ticket || page.state == State.FREE) throw new IllegalStateException("Expired CPU frame");
        return page;
    }

    private Page<T> require(long ticket, State expected) {
        var page = checked(ticket);
        if (page.state != expected) throw new IllegalStateException("CPU frame is " + page.state);
        return page;
    }

    private void checkThread() {
        if (owner != Thread.currentThread()) throw new IllegalStateException("Wrong CPU frame thread");
    }
}
