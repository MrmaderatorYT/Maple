package com.ccs.maple.util;

import android.system.Os;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** Sizes of a disk image. */
public final class DiskInfo {
    private static final int QCOW_MAGIC = 0x514649fb; // "QFI\xfb"

    private DiskInfo() {
    }

    /** Size of the disk the guest sees, or -1 if the format does not tell easily. */
    public static long virtualSize(File image) {
        try (DataInputStream in = new DataInputStream(new FileInputStream(image))) {
            if (image.length() >= 32 && in.readInt() == QCOW_MAGIC) {
                in.readInt();  // version
                in.readLong(); // backing file offset
                in.readInt();  // backing file name length
                in.readInt();  // cluster bits
                long size = in.readLong();
                return size >= 0 ? size : -1;
            }
        } catch (IOException e) {
            return -1;
        }
        String n = image.getName();
        return n.endsWith(".img") || n.endsWith(".raw") ? image.length() : -1;
    }

    /** What the image really takes on the phone; a sparse file is longer than that. */
    public static long usedBytes(File image) {
        try {
            return Os.stat(image.getPath()).st_blocks * 512;
        } catch (Exception e) {
            return image.length();
        }
    }
}
