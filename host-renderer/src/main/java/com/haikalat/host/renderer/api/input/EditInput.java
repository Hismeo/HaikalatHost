package com.haikalat.host.renderer.api.input;

/** Optional exact inputs for reusing X rows during repeated edits.
 * The token changes with shading coefficients and resource generations.
 * A nonnegative sample must identify all static material, opacity and lighting
 * inputs at that location. Unknown or callback-dependent cells return -1.
 * Supported static models must read at most a one-cell halo. Block entities,
 * fluids and any other per-cell side effects must return -1. */
public interface EditInput extends SectionInput.Snapshot {
    final class Generation {}
    Generation editGeneration();
    boolean editAmbient();
    int editSample(int cell);
    default boolean interiorOnly() { return false; }
    /** Number of section snapshots required out of the surrounding 3x3x3. */
    default int capturedParts() { return interiorOnly() ? 1 : 27; }
}
