package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;

import com.ccs.maple.R;
import com.ccs.maple.display.GamepadMap;
import com.ccs.maple.model.VmConfig;

import java.util.ArrayList;
import java.util.List;

/** Shows what every gamepad control does and lets the user change it. */
final class GamepadDialog {
    private GamepadDialog() {
    }

    /** {@code save} stores the VM's settings after a change. */
    static void show(Activity a, VmConfig vm, Runnable save) {
        String[] controls = GamepadMap.controls();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(a, android.R.layout.simple_list_item_1,
                lines(a, vm, controls));
        ListView list = new ListView(a);
        TextView hint = new TextView(a);
        int pad = (int) (16 * a.getResources().getDisplayMetrics().density);
        hint.setPadding(pad, pad / 2, pad, pad / 2);
        hint.setText(R.string.gamepad_hint);
        list.addHeaderView(hint, null, false);
        list.setAdapter(adapter);
        Runnable changed = () -> {
            save.run();
            adapter.clear();
            adapter.addAll(lines(a, vm, controls));
        };
        list.setOnItemClickListener((p, v, pos, id) -> {
            int i = pos - list.getHeaderViewsCount();
            if (i < 0) return;
            ActionPicker.show(a, label(a, controls[i]), true, action -> {
                GamepadMap.assign(vm.gamepad, controls[i], action);
                changed.run();
            });
        });
        AlertDialog dialog = new AlertDialog.Builder(a)
                .setTitle(R.string.m_gamepad)
                .setView(list)
                .setNeutralButton(R.string.pad_reset, null)
                .setPositiveButton(R.string.action_close, null)
                .show();
        // Set here so that the dialog stays open and shows the result.
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            vm.gamepad.clear();
            changed.run();
        });
    }

    private static List<String> lines(Activity a, VmConfig vm, String[] controls) {
        List<String> out = new ArrayList<>();
        for (String c : controls) {
            out.add(label(a, c) + "  –  " + (GamepadMap.action(vm.gamepad, c) == null
                    ? a.getString(R.string.pad_nothing)
                    : ActionPicker.name(a, GamepadMap.action(vm.gamepad, c))));
        }
        return out;
    }

    private static String label(Activity a, String control) {
        switch (control) {
            case GamepadMap.UP:
                return a.getString(R.string.gamepad_dpad, "↑");
            case GamepadMap.DOWN:
                return a.getString(R.string.gamepad_dpad, "↓");
            case GamepadMap.LEFT:
                return a.getString(R.string.gamepad_dpad, "←");
            case GamepadMap.RIGHT:
                return a.getString(R.string.gamepad_dpad, "→");
            case GamepadMap.STICK_UP:
                return a.getString(R.string.gamepad_stick, "↑");
            case GamepadMap.STICK_DOWN:
                return a.getString(R.string.gamepad_stick, "↓");
            case GamepadMap.STICK_LEFT:
                return a.getString(R.string.gamepad_stick, "←");
            case GamepadMap.STICK_RIGHT:
                return a.getString(R.string.gamepad_stick, "→");
            default:
                return control;
        }
    }
}
