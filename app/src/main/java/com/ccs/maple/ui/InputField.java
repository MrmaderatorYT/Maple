package com.ccs.maple.ui;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;

/** A single text field as the content of a dialog. */
final class InputField {
    private InputField() {
    }

    /** Lines the field up with the dialog's text; typing replaces what is already in it. */
    static View inDialog(Context c, EditText field) {
        FrameLayout wrap = new FrameLayout(c);
        int pad = (int) (20 * c.getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(field);
        field.selectAll();
        field.requestFocus();
        return wrap;
    }
}
