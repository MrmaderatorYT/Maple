package com.ccs.maple.util;

import android.app.ActivityManager;
import android.content.Context;

/** The phone's own memory, which limits how much a VM can be given. */
public final class HostMemory {
    private HostMemory() {
    }

    public static long totalBytes(Context c) {
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(mi);
        return mi.totalMem;
    }

    /**
     * The most a VM should be given: about 60% of the memory. Android needs the rest, and closes
     * the emulator without warning when it runs out.
     */
    public static int safeGuestMb(long totalBytes) {
        long mb = totalBytes / (1024 * 1024) * 6 / 10;
        return (int) Math.max(128, mb / 128 * 128);
    }
}
