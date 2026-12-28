package com.ccs.maple.model;

import java.util.Arrays;

/**
 * What an on-screen or gamepad button does in the guest: holds down one or more keys, or a mouse
 * button. Stored as text: {@code key:1d+38} (scancodes in hex) or {@code mouse:1}.
 */
public final class InputAction {
    public static final int MOUSE_LEFT = 1;
    public static final int MOUSE_MIDDLE = 2;
    public static final int MOUSE_RIGHT = 4;

    private static final int MAX_KEYS = 4;

    /** Scancodes as in {@code Keymap}; empty for a mouse button. */
    public final int[] keys;
    /** One of the MOUSE constants, or 0 for keys. */
    public final int mouse;

    private InputAction(int[] keys, int mouse) {
        this.keys = keys;
        this.mouse = mouse;
    }

    public static InputAction key(int... qnums) {
        return new InputAction(qnums.clone(), 0);
    }

    public static InputAction mouse(int button) {
        return new InputAction(new int[0], button);
    }

    /** Returns null when the text does not describe an action (also for ""). */
    public static InputAction parse(String text) {
        if (text == null) return null;
        try {
            if (text.startsWith("mouse:")) {
                int b = Integer.parseInt(text.substring(6));
                return b == MOUSE_LEFT || b == MOUSE_MIDDLE || b == MOUSE_RIGHT ? mouse(b) : null;
            }
            if (!text.startsWith("key:")) return null;
            String[] parts = text.substring(4).split("\\+");
            if (parts.length > MAX_KEYS) return null;
            int[] keys = new int[parts.length];
            for (int i = 0; i < parts.length; i++) {
                keys[i] = Integer.parseInt(parts[i], 16);
                if (keys[i] <= 0 || keys[i] > 0xff) return null;
            }
            return new InputAction(keys, 0);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public String toString() {
        if (mouse != 0) return "mouse:" + mouse;
        StringBuilder sb = new StringBuilder("key:");
        for (int i = 0; i < keys.length; i++) {
            if (i > 0) sb.append('+');
            sb.append(Integer.toHexString(keys[i]));
        }
        return sb.toString();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof InputAction && ((InputAction) o).mouse == mouse
                && Arrays.equals(((InputAction) o).keys, keys);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(keys) * 31 + mouse;
    }
}
