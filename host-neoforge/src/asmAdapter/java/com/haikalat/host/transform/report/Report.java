package com.haikalat.host.transform.report;

public final class Report {
    private static final System.Logger LOG = System.getLogger("HaikalatHost/ASM");

    public static void note(String message) {
        LOG.log(System.Logger.Level.INFO, "[HaikalatHost ASM v1] " + message);
    }

    private Report() {}
}
