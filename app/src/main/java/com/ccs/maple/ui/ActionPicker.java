package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;

import com.ccs.maple.R;
import com.ccs.maple.display.KeyNames;
import com.ccs.maple.display.Keymap;
import com.ccs.maple.model.InputAction;

import java.util.ArrayList;
import java.util.List;

/** Lets the user choose what a button does: a key, a key with Ctrl/Alt/Shift/Win, or a click. */
final class ActionPicker {

    interface OnPicked {
        /** {@code null}: the button does nothing. */
        void onPicked(InputAction action);
    }

    private ActionPicker() {
    }

    static String name(Activity a, InputAction action) {
        return KeyNames.of(action, new String[]{a.getString(R.string.mouse_left),
                a.getString(R.string.mouse_middle), a.getString(R.string.mouse_right)});
    }

    static void show(Activity a, String title, boolean allowNone, OnPicked done) {
        List<InputAction> actions = new ArrayList<>();
        if (allowNone) actions.add(null);
        actions.add(InputAction.mouse(InputAction.MOUSE_LEFT));
        actions.add(InputAction.mouse(InputAction.MOUSE_RIGHT));
        actions.add(InputAction.mouse(InputAction.MOUSE_MIDDLE));
        for (int k : KeyNames.keys()) actions.add(InputAction.key(k));
        List<String> names = new ArrayList<>();
        for (InputAction x : actions) {
            names.add(x == null ? a.getString(R.string.pad_nothing) : name(a, x));
        }

        LinearLayout page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(a);
        int side = (int) (16 * a.getResources().getDisplayMetrics().density);
        row.setPadding(side, side / 2, side, 0);
        CheckBox[] with = new CheckBox[KeyNames.MODIFIERS.length];
        for (int i = 0; i < with.length; i++) {
            with[i] = new CheckBox(a);
            with[i].setText(KeyNames.of(KeyNames.MODIFIERS[i]) + " +");
            row.addView(with[i], new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        page.addView(row);
        ListView list = new ListView(a);
        list.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_list_item_1, names));
        page.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                0, 1f));

        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(title).setView(page)
                .setNegativeButton(android.R.string.cancel, null).show();
        list.setOnItemClickListener((p, v, pos, id) -> {
            dialog.dismiss();
            InputAction picked = actions.get(pos);
            done.onPicked(picked == null || picked.mouse != 0 ? picked
                    : chord(picked.keys[0], with));
        });
    }

    private static InputAction chord(int key, CheckBox[] with) {
        List<Integer> keys = new ArrayList<>();
        for (int i = 0; i < with.length && !Keymap.isModifier(key); i++) {
            // At most three, so that the action stays within what InputAction can store.
            if (with[i].isChecked() && keys.size() < 3) keys.add(KeyNames.MODIFIERS[i]);
        }
        keys.add(key);
        int[] out = new int[keys.size()];
        for (int i = 0; i < out.length; i++) out[i] = keys.get(i);
        return InputAction.key(out);
    }
}
