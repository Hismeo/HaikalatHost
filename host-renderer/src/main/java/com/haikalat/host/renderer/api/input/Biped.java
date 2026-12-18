package com.haikalat.host.renderer.api.input;

/** Borrowed humanoid state. All translations use the model's original pixel units. */
public final class Biped {
    public enum Arm { EMPTY, ITEM, BLOCK, BOW, SPEAR, CHARGE, AIM, SPYGLASS, HORN, BRUSH }

    public Arm right, left;
    public boolean rightMain, using, useRight, attackRight, twoHandOff;
    public boolean crouched, crouchView, gliding, swimming, chestArmor, aggressive, hasBow;
    public float speedSquared, swimAmount, previousPitch, charge;

    /** Resolved root positions. Paired shoulders are symmetric about the torso. */
    public static final class Offsets {
        public float head, body, shoulder, hip, legZ, shoulderX, shoulderZ, capeY, capeZ;
    }
}
