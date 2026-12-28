package com.ccs.maple.util;

import android.content.Context;

import com.ccs.maple.R;

import java.util.Locale;

/** Sizes for people: "512 MB", "1.5 GB", in the language of the app. */
public final class Sizes {
    private static final int[] UNITS = {R.string.unit_b, R.string.unit_kb, R.string.unit_mb,
            R.string.unit_gb, R.string.unit_tb};

    private Sizes() {
    }

    public static String format(Context c, long bytes) {
        int unit = 0;
        double v = Math.max(0, bytes);
        while (v >= 1024 && unit < UNITS.length - 1) {
            v /= 1024;
            unit++;
        }
        return number(v, c.getResources().getConfiguration().getLocales().get(0)) + "\u00a0"
                + c.getString(UNITS[unit]);
    }

    /** One digit after the point where it matters: 1.5, but 2 and 353. */
    static String number(double v, Locale locale) {
        double tenths = Math.round(v * 10) / 10.0;
        return v >= 100 || tenths == Math.rint(tenths) ? String.format(locale, "%.0f", v)
                : String.format(locale, "%.1f", tenths);
    }
}
