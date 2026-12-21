package com.haikalat.host.minecraft.lifecycle;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.Platform;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.opengl.GL46C.GL_CONTEXT_FLAG_DEBUG_BIT;

class NvidiaSubmissionTest {
    @Test void leaveDebugContextsAndOtherDriversAlone() {
        String nvidia = "NVIDIA Corporation";
        assertTrue(NvidiaSubmission.eligible(Platform.WINDOWS, nvidia, 1, false));
        assertFalse(NvidiaSubmission.eligible(Platform.WINDOWS, nvidia, GL_CONTEXT_FLAG_DEBUG_BIT, false));
        assertFalse(NvidiaSubmission.eligible(Platform.WINDOWS, nvidia, 0, true));
        assertFalse(NvidiaSubmission.eligible(Platform.LINUX, nvidia, 0, false));
        assertFalse(NvidiaSubmission.eligible(Platform.WINDOWS, "AMD", 0, false));
        assertFalse(NvidiaSubmission.eligible(Platform.WINDOWS, null, 0, false));
    }
}
