package com.ccs.maple.util;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** The last picture of a VM's screen, shown in the list. */
public final class Thumbnail {
    /** Wide enough for the list on any phone. */
    public static final int WIDTH = 360;
    private static final String NAME = "thumb.jpg";

    private Thumbnail() {
    }

    /** Stores the picture; does nothing if the VM has been deleted meanwhile. */
    public static synchronized void save(File vmDir, Bitmap picture) {
        if (!new File(vmDir, "config.json").isFile()) return;
        File tmp = new File(vmDir, NAME + ".tmp");
        boolean ok;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            ok = picture.compress(Bitmap.CompressFormat.JPEG, 80, out);
        } catch (IOException e) {
            ok = false;
        }
        // The list goes on showing the previous picture if this did not work.
        if (!ok || !tmp.renameTo(new File(vmDir, NAME))) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** Returns null when there is none. */
    public static Bitmap load(File vmDir) {
        return BitmapFactory.decodeFile(new File(vmDir, NAME).getPath());
    }

    /** Changes whenever the picture does; 0 when there is none. */
    public static long version(File vmDir) {
        return new File(vmDir, NAME).lastModified();
    }
}
