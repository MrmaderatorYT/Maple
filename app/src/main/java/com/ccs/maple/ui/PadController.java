package com.ccs.maple.ui;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.ccs.maple.R;
import com.ccs.maple.display.InputMapper;
import com.ccs.maple.display.Keymap;
import com.ccs.maple.model.InputAction;
import com.ccs.maple.model.PadButton;
import com.ccs.maple.model.VmConfig;

import java.util.HashMap;
import java.util.Map;

/**
 * The user's own buttons over the guest screen. They are added straight to the stage that also
 * holds the screen, not to a layer of their own: a layer that has one finger on a button would
 * get all the others too, and the pointer could not be moved while a button is held.
 */
final class PadController {
    private static final int DEFAULT_SIZE = 56;
    private static final int STEP = 60;

    private final Activity activity;
    private final VmConfig vm;
    private final FrameLayout stage;
    private final InputMapper mapper;
    private final Runnable save;
    private final float density;
    private final Map<PadButton, TextView> views = new HashMap<>();
    private View scrim;
    private View toolbar;
    private boolean visible;

    /** {@code save} stores the VM's settings. */
    PadController(Activity activity, VmConfig vm, FrameLayout stage, InputMapper mapper,
                  Runnable save) {
        this.activity = activity;
        this.vm = vm;
        this.stage = stage;
        this.mapper = mapper;
        this.save = save;
        density = activity.getResources().getDisplayMetrics().density;
        stage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) stage.post(this::placeAll);
        });
    }

    private boolean editing() {
        return toolbar != null;
    }

    void setVisible(boolean on) {
        if (!on && editing()) finishEditing();
        visible = on;
        if (on && vm.pad.isEmpty()) addDefaults();
        rebuild();
    }

    private void rebuild() {
        for (TextView v : views.values()) stage.removeView(v);
        views.clear();
        if (!visible) return;
        for (PadButton b : vm.pad) addView(b);
        placeAll();
        if (toolbar != null) toolbar.bringToFront();
    }

    /** Arrows on the left, the keys most programs and games need on the right. */
    private void addDefaults() {
        int bottom = -STEP / 2 - 8;
        add(Keymap.LEFT, 40, bottom - STEP / 2);
        add(Keymap.RIGHT, 40 + 2 * STEP, bottom - STEP / 2);
        add(Keymap.UP, 40 + STEP, bottom - STEP);
        add(Keymap.DOWN, 40 + STEP, bottom);
        add(Keymap.ENTER, -40, bottom);
        add(Keymap.SPACE, -40 - STEP, bottom);
        add(Keymap.CTRL, -40, bottom - STEP);
        add(Keymap.ALT, -40 - STEP, bottom - STEP);
        add(Keymap.ESC, 40, 40);
    }

    private void add(int key, int x, int y) {
        vm.pad.add(new PadButton("", InputAction.key(key).toString(), x, y, DEFAULT_SIZE));
    }

    private void addView(PadButton b) {
        TextView v = new TextView(activity);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(Color.WHITE);
        v.setTextSize(13);
        v.setMaxLines(2);
        int inset = (int) (4 * density);
        v.setPadding(inset, 0, inset, 0);
        v.setFocusable(false);
        views.put(b, v);
        int size = Math.round(b.size * density);
        stage.addView(v, new FrameLayout.LayoutParams(size, size));
        style(b, v, false);
        listen(b, v);
    }

    private void style(PadButton b, TextView v, boolean pressed) {
        v.setText(b.label.isEmpty()
                ? ActionPicker.name(activity, InputAction.parse(b.action)) : b.label);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(pressed ? 0xB0FF7A3D : 0x66303038);
        bg.setStroke(Math.round(density * (editing() ? 2 : 1)),
                editing() ? activity.getColor(R.color.accent) : 0x88FFFFFF);
        v.setBackground(bg);
    }

    private void placeAll() {
        for (Map.Entry<PadButton, TextView> e : views.entrySet()) {
            place(e.getKey(), e.getValue());
        }
    }

    private void place(PadButton b, View v) {
        if (stage.getWidth() == 0) return;
        int w = Math.round(stage.getWidth() / density);
        int h = Math.round(stage.getHeight() / density);
        v.setX((PadButton.place(b.x, w, b.size) - b.size / 2f) * density);
        v.setY((PadButton.place(b.y, h, b.size) - b.size / 2f) * density);
    }

    @SuppressLint("ClickableViewAccessibility") // holding a key down has no click equivalent
    private void listen(PadButton b, TextView v) {
        int slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        float[] start = new float[4];
        boolean[] dragged = {false};
        v.setOnTouchListener((view, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    start[0] = e.getRawX();
                    start[1] = e.getRawY();
                    start[2] = v.getX();
                    start[3] = v.getY();
                    dragged[0] = false;
                    if (!editing()) {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        mapper.press(b, InputAction.parse(b.action));
                        style(b, v, true);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!editing()) return true;
                    float dx = e.getRawX() - start[0];
                    float dy = e.getRawY() - start[1];
                    if (!dragged[0] && Math.hypot(dx, dy) < slop) return true;
                    dragged[0] = true;
                    int half = b.size / 2;
                    b.x = PadButton.store(Math.round((start[2] + dx) / density) + half,
                            Math.round(stage.getWidth() / density));
                    b.y = PadButton.store(Math.round((start[3] + dy) / density) + half,
                            Math.round(stage.getHeight() / density));
                    place(b, v);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    mapper.release(b);
                    style(b, v, false);
                    if (editing() && !dragged[0]
                            && e.getActionMasked() == MotionEvent.ACTION_UP) {
                        showOptions(b);
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    // ------------------------------------------------------------------ editing

    void startEditing() {
        if (editing()) return;
        mapper.releaseAll();
        // Dims the guest screen and keeps touches away from it.
        scrim = new View(activity);
        scrim.setBackgroundColor(0x80000000);
        scrim.setClickable(true);
        stage.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView hint = new TextView(activity);
        hint.setText(R.string.pad_edit_hint);
        hint.setTextColor(Color.WHITE);
        hint.setGravity(Gravity.CENTER);
        bar.addView(hint);
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.CENTER_HORIZONTAL);
        buttons.addView(button(R.string.pad_add, v -> addButton()));
        buttons.addView(button(R.string.pad_reset, v -> confirmReset()));
        buttons.addView(button(R.string.pad_done, v -> finishEditing()));
        bar.addView(buttons);
        toolbar = bar;
        stage.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        visible = true;
        rebuild();
    }

    private Button button(int text, View.OnClickListener l) {
        Button b = new Button(activity, null, android.R.attr.borderlessButtonStyle);
        b.setText(text);
        b.setTextColor(activity.getColor(R.color.accent));
        b.setFocusable(false);
        b.setOnClickListener(l);
        return b;
    }

    /** Ends editing, if it is going on, and stores the buttons. */
    void finishEditing() {
        if (!editing()) return;
        stage.removeView(scrim);
        stage.removeView(toolbar);
        scrim = null;
        toolbar = null;
        rebuild();
        save.run();
    }

    private void addButton() {
        ActionPicker.show(activity, activity.getString(R.string.pad_add), false, action -> {
            if (!editing()) return;
            int w = Math.round(stage.getWidth() / density);
            int h = Math.round(stage.getHeight() / density);
            vm.pad.add(new PadButton("", action.toString(), PadButton.store(w / 2, w),
                    PadButton.store(h / 4, h), DEFAULT_SIZE));
            rebuild();
        });
    }

    private void confirmReset() {
        new AlertDialog.Builder(activity)
                .setMessage(R.string.pad_reset_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.pad_reset, (d, w) -> {
                    vm.pad.clear();
                    addDefaults();
                    rebuild();
                })
                .show();
    }

    private void showOptions(PadButton b) {
        String title = ActionPicker.name(activity, InputAction.parse(b.action));
        String[] items = {activity.getString(R.string.pad_change_action),
                activity.getString(R.string.pad_change_label),
                activity.getString(R.string.pad_bigger), activity.getString(R.string.pad_smaller),
                activity.getString(R.string.action_delete)};
        new AlertDialog.Builder(activity).setTitle(title).setItems(items, (d, which) -> {
            switch (which) {
                case 0:
                    ActionPicker.show(activity, title, false, action -> {
                        b.action = action.toString();
                        rebuild();
                    });
                    break;
                case 1:
                    askLabel(b);
                    break;
                case 2:
                    b.size = Math.min(PadButton.MAX_SIZE, b.size + 12);
                    break;
                case 3:
                    b.size = Math.max(PadButton.MIN_SIZE, b.size - 12);
                    break;
                default:
                    vm.pad.remove(b);
                    break;
            }
            rebuild();
        }).show();
    }

    private void askLabel(PadButton b) {
        EditText text = new EditText(activity);
        text.setInputType(InputType.TYPE_CLASS_TEXT);
        text.setText(b.label);
        new AlertDialog.Builder(activity)
                .setTitle(R.string.pad_change_label)
                .setMessage(R.string.pad_label_hint)
                .setView(InputField.inDialog(activity, text))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    String s = text.getText().toString().trim();
                    b.label = s.length() > 12 ? s.substring(0, 12) : s;
                    rebuild();
                })
                .show();
    }
}
