package com.ccs.maple.display;

import android.view.KeyEvent;

import com.ccs.maple.model.InputAction;

import java.util.LinkedHashMap;
import java.util.Map;

/** The controls of a gamepad and what each of them does in the guest. */
public final class GamepadMap {
    public static final String UP = "UP", DOWN = "DOWN", LEFT = "LEFT", RIGHT = "RIGHT";
    public static final String STICK_UP = "LS_UP", STICK_DOWN = "LS_DOWN", STICK_LEFT = "LS_LEFT",
            STICK_RIGHT = "LS_RIGHT";
    public static final String L2 = "L2", R2 = "R2";

    /** Defaults suit old PC games: arrows, Ctrl, Alt, Space and Shift, plus the mouse buttons. */
    private static final Map<String, InputAction> DEFAULTS = new LinkedHashMap<>();

    static {
        DEFAULTS.put(UP, InputAction.key(Keymap.UP));
        DEFAULTS.put(DOWN, InputAction.key(Keymap.DOWN));
        DEFAULTS.put(LEFT, InputAction.key(Keymap.LEFT));
        DEFAULTS.put(RIGHT, InputAction.key(Keymap.RIGHT));
        DEFAULTS.put(STICK_UP, InputAction.key(Keymap.UP));
        DEFAULTS.put(STICK_DOWN, InputAction.key(Keymap.DOWN));
        DEFAULTS.put(STICK_LEFT, InputAction.key(Keymap.LEFT));
        DEFAULTS.put(STICK_RIGHT, InputAction.key(Keymap.RIGHT));
        DEFAULTS.put("A", InputAction.key(Keymap.CTRL));
        DEFAULTS.put("B", InputAction.key(Keymap.ALT));
        DEFAULTS.put("X", InputAction.key(Keymap.SPACE));
        DEFAULTS.put("Y", InputAction.key(Keymap.SHIFT));
        DEFAULTS.put("L1", InputAction.mouse(InputAction.MOUSE_RIGHT));
        DEFAULTS.put("R1", InputAction.mouse(InputAction.MOUSE_LEFT));
        DEFAULTS.put(L2, InputAction.key(Keymap.TAB));
        DEFAULTS.put(R2, InputAction.key(Keymap.qnum(KeyEvent.KEYCODE_E)));
        DEFAULTS.put("SELECT", InputAction.key(Keymap.ESC));
        DEFAULTS.put("START", InputAction.key(Keymap.ENTER));
        DEFAULTS.put("L3", null);
        DEFAULTS.put("R3", InputAction.mouse(InputAction.MOUSE_MIDDLE));
    }

    private GamepadMap() {
    }

    public static String[] controls() {
        return DEFAULTS.keySet().toArray(new String[0]);
    }

    /** What {@code control} does; null for nothing. {@code changes} is {@code VmConfig.gamepad}. */
    public static InputAction action(Map<String, String> changes, String control) {
        String own = changes.get(control);
        return own == null ? DEFAULTS.get(control) : InputAction.parse(own);
    }

    /** Assigns an action (or null for none); only differences from the defaults are kept. */
    public static void assign(Map<String, String> changes, String control, InputAction action) {
        InputAction def = DEFAULTS.get(control);
        if (action == null ? def == null : action.equals(def)) changes.remove(control);
        else changes.put(control, action == null ? "" : action.toString());
    }

    /** The control behind an Android key code, or null. */
    public static String control(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A:
                return "A";
            case KeyEvent.KEYCODE_BUTTON_B:
                return "B";
            case KeyEvent.KEYCODE_BUTTON_X:
                return "X";
            case KeyEvent.KEYCODE_BUTTON_Y:
                return "Y";
            case KeyEvent.KEYCODE_BUTTON_L1:
                return "L1";
            case KeyEvent.KEYCODE_BUTTON_R1:
                return "R1";
            case KeyEvent.KEYCODE_BUTTON_L2:
                return L2;
            case KeyEvent.KEYCODE_BUTTON_R2:
                return R2;
            case KeyEvent.KEYCODE_BUTTON_SELECT:
                return "SELECT";
            case KeyEvent.KEYCODE_BUTTON_START:
                return "START";
            case KeyEvent.KEYCODE_BUTTON_THUMBL:
                return "L3";
            case KeyEvent.KEYCODE_BUTTON_THUMBR:
                return "R3";
            case KeyEvent.KEYCODE_DPAD_UP:
                return UP;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return RIGHT;
            default:
                return null;
        }
    }

    /** Whether a stick or trigger counts as pushed; it has to come back further to let go. */
    static boolean pushed(float value, boolean before) {
        return value > (before ? 0.35f : 0.5f);
    }

    /** Pointer speed for a stick position, -1..1: nothing near the centre, then ever faster. */
    static float pointerSpeed(float value) {
        float v = (Math.abs(value) - 0.15f) / 0.85f;
        return v <= 0 ? 0 : Math.signum(value) * Math.min(1f, v) * Math.min(1f, v);
    }
}
