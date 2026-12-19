package com.ccs.maple.ui;

import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/**
 * Apps that target Android 15 or newer are always drawn edge to edge: the window reaches
 * under the status bar, the action bar and the navigation bar, and the keyboard no longer
 * resizes it. Each screen has to keep its own content out of those areas.
 */
final class Insets {
    private Insets() {
    }

    /**
     * For screens with an action bar: pads {@code root} so that nothing is hidden behind the
     * bars or the keyboard.
     */
    static void fit(View root) {
        root.setFitsSystemWindows(true);
        root.requestApplyInsets();
    }

    /**
     * For the full-screen VM display: only the bottom is padded, for the keyboard and for the
     * navigation bar while it is showing. The picture may still run under the camera cutout.
     */
    static void fitBottom(View root) {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                bottom = Math.max(insets.getInsets(WindowInsets.Type.ime()).bottom,
                        insets.getInsets(WindowInsets.Type.systemBars()).bottom);
            } else {
                bottom = legacyBottom(insets);
            }
            v.setPadding(0, 0, 0, bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    @SuppressWarnings("deprecation")
    private static int legacyBottom(WindowInsets insets) {
        return insets.getSystemWindowInsetBottom();
    }
}
