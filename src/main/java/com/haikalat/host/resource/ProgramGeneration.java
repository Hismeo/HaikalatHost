package com.haikalat.host.resource;

/**
 * Link lifetime belongs to a Blaze3D shader, not its reusable GL name.
 * Its vanilla sampler table is populated once, immediately after the constructor's
 * link. A subsequent link invalidates the table even if it uses the same program ID.
 */
public interface ProgramGeneration {
    void haikalatHost$advanceProgram();
    long haikalatHost$programGeneration();

    static boolean originalLink(Object shader) {
        return shader instanceof ProgramGeneration tracked && tracked.haikalatHost$programGeneration() == 1;
    }
}
