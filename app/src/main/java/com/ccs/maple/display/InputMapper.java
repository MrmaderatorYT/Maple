package com.ccs.maple.display;

import android.os.Handler;
import android.os.Looper;

import com.ccs.maple.model.InputAction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Holds guest keys and mouse buttons down for on-screen and gamepad buttons. A key that several
 * buttons hold is released with the last of them. Main thread only.
 */
public final class InputMapper {

    /** Where the presses go. */
    public interface Target {
        void holdKey(int qnum, boolean down);

        void holdMouse(int button, boolean down);
    }

    private static final long REPEAT_DELAY_MS = 450;
    private static final long REPEAT_MS = 60;

    private final Target target;
    private final Handler handler;
    private final Map<Object, InputAction> held = new HashMap<>();
    private final Map<Integer, Integer> keyCount = new HashMap<>();
    private final Map<Integer, Integer> mouseCount = new HashMap<>();
    /** The key that repeats while it is held, as on a real keyboard; 0 = none. */
    private int repeating;

    private final Runnable repeat = new Runnable() {
        @Override
        public void run() {
            if (repeating == 0) return;
            target.holdKey(repeating, true);
            handler.postDelayed(this, REPEAT_MS);
        }
    };

    public InputMapper(Target target) {
        this(target, new Handler(Looper.getMainLooper()));
    }

    /** {@code handler} may be null: then keys do not repeat. */
    InputMapper(Target target, Handler handler) {
        this.target = target;
        this.handler = handler;
    }

    /** {@code source} is the button being pressed; pressing it twice has no effect. */
    public void press(Object source, InputAction action) {
        if (action == null || held.containsKey(source)) return;
        held.put(source, action);
        if (action.mouse != 0 && count(mouseCount, action.mouse, 1) == 1) {
            target.holdMouse(action.mouse, true);
        }
        for (int k : action.keys) {
            if (count(keyCount, k, 1) == 1) target.holdKey(k, true);
            if (!Keymap.isModifier(k)) startRepeat(k);
        }
    }

    public void release(Object source) {
        InputAction action = held.remove(source);
        if (action == null) return;
        if (action.mouse != 0 && count(mouseCount, action.mouse, -1) == 0) {
            target.holdMouse(action.mouse, false);
        }
        for (int i = action.keys.length - 1; i >= 0; i--) {
            int k = action.keys[i];
            if (count(keyCount, k, -1) > 0) continue;
            if (k == repeating) stopRepeat();
            target.holdKey(k, false);
        }
    }

    /** Lets go of everything, for example when the VM screen loses the focus. */
    public void releaseAll() {
        for (Object source : new ArrayList<>(held.keySet())) release(source);
        stopRepeat();
    }

    private static int count(Map<Integer, Integer> counts, int key, int change) {
        int n = counts.getOrDefault(key, 0) + change;
        counts.put(key, n);
        return n;
    }

    private void startRepeat(int key) {
        if (handler == null) return;
        handler.removeCallbacks(repeat);
        repeating = key;
        handler.postDelayed(repeat, REPEAT_DELAY_MS);
    }

    private void stopRepeat() {
        repeating = 0;
        if (handler != null) handler.removeCallbacks(repeat);
    }
}
