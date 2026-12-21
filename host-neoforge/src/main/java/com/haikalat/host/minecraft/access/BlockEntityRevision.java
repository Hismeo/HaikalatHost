package com.haikalat.host.minecraft.access;

/** A fresh insertion or a caller borrowing the mutable block entity table invalidates its row index. */
public interface BlockEntityRevision {
    int host$blockEntityRevision();
}
