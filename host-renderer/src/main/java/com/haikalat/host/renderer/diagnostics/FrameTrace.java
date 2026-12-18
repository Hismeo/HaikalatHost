package com.haikalat.host.renderer.diagnostics;

/**
 * Bounded diagnostics. No string building, timestamp or logging in the disabled case.
 * Frame and submission numbers refer to the active world, including resource reloads.
 */
public final class FrameTrace {
    private final StringBuilder log;
    private final int limit;
    private long frame;
    private static final int MAX_LENGTH = 32 * 1024;

    public FrameTrace(int limit) {
        this.limit = Math.clamp(limit, 0, 32);
        log = this.limit == 0 ? null : new StringBuilder(1024);
    }

    public void begin(long number) { frame = number; }

    private boolean enabled() {
        return log != null && frame <= limit && log.length() < MAX_LENGTH;
    }

    public void slot(String action, int slot, long value) {
        if (enabled()) log.append("FRAME ").append(frame).append(" slot=").append(slot == 0 ? 'A' : 'B')
                .append(' ').append(action).append('=').append(value).append('\n');
    }

    public void submit(String first, String last, int passes, int commands) {
        if (enabled()) log.append("FRAME ").append(frame).append(" submit=").append(first)
                .append("..").append(last).append(" passes=").append(passes)
                .append(" records=").append(commands).append('\n');
    }

    public void event(String name, boolean physical, boolean submitted) {
        if (enabled()) log.append("FRAME ").append(frame).append(" event=").append(name)
                .append(" physical=").append(physical).append(" submitted=").append(submitted).append('\n');
    }

    public String report() { return log == null ? "" : log.toString(); }
}
