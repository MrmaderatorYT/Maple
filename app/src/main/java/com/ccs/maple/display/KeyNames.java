package com.ccs.maple.display;

import android.view.KeyEvent;

import com.ccs.maple.model.InputAction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Names of PC keys, for assigning them to buttons. */
public final class KeyNames {
    /** The keys that are held together with another one. */
    public static final int[] MODIFIERS = {Keymap.CTRL, Keymap.ALT, Keymap.SHIFT, Keymap.WIN};

    private static final Map<Integer, String> NAMES = new LinkedHashMap<>();

    static {
        put("↑", Keymap.UP);
        put("↓", Keymap.DOWN);
        put("←", Keymap.LEFT);
        put("→", Keymap.RIGHT);
        put("Enter", Keymap.ENTER);
        put("Esc", Keymap.ESC);
        put("Space", Keymap.SPACE);
        put("Tab", Keymap.TAB);
        put("Backspace", Keymap.BACKSPACE);
        put("Ctrl", Keymap.CTRL);
        put("Alt", Keymap.ALT);
        put("Shift", Keymap.SHIFT);
        put("Win", Keymap.WIN);
        for (int i = 0; i < 26; i++) {
            put(String.valueOf((char) ('A' + i)), Keymap.qnum(KeyEvent.KEYCODE_A + i));
        }
        for (int i = 0; i < 10; i++) put(String.valueOf(i), Keymap.qnum(KeyEvent.KEYCODE_0 + i));
        for (int i = 1; i <= 12; i++) put("F" + i, Keymap.fkey(i));
        put("Ins", Keymap.INSERT);
        put("Del", Keymap.DELETE);
        put("Home", Keymap.HOME);
        put("End", Keymap.END);
        put("PgUp", Keymap.PGUP);
        put("PgDn", Keymap.PGDN);
        put("-", Keymap.qnum(KeyEvent.KEYCODE_MINUS));
        put("=", Keymap.qnum(KeyEvent.KEYCODE_EQUALS));
        put("[", Keymap.qnum(KeyEvent.KEYCODE_LEFT_BRACKET));
        put("]", Keymap.qnum(KeyEvent.KEYCODE_RIGHT_BRACKET));
        put(";", Keymap.qnum(KeyEvent.KEYCODE_SEMICOLON));
        put("'", Keymap.qnum(KeyEvent.KEYCODE_APOSTROPHE));
        put("`", Keymap.qnum(KeyEvent.KEYCODE_GRAVE));
        put("\\", Keymap.qnum(KeyEvent.KEYCODE_BACKSLASH));
        put(",", Keymap.qnum(KeyEvent.KEYCODE_COMMA));
        put(".", Keymap.qnum(KeyEvent.KEYCODE_PERIOD));
        put("/", Keymap.qnum(KeyEvent.KEYCODE_SLASH));
        for (int i = 0; i < 10; i++) {
            put("Num " + i, Keymap.qnum(KeyEvent.KEYCODE_NUMPAD_0 + i));
        }
        put("Num +", Keymap.qnum(KeyEvent.KEYCODE_NUMPAD_ADD));
        put("Num -", Keymap.qnum(KeyEvent.KEYCODE_NUMPAD_SUBTRACT));
        put("Num Enter", Keymap.qnum(KeyEvent.KEYCODE_NUMPAD_ENTER));
    }

    private KeyNames() {
    }

    private static void put(String name, int qnum) {
        NAMES.put(qnum, name);
    }

    /** Scancodes of all keys that can be assigned, in the order to list them. */
    public static List<Integer> keys() {
        return new ArrayList<>(NAMES.keySet());
    }

    public static String of(int qnum) {
        String n = NAMES.get(qnum);
        return n != null ? n : "0x" + Integer.toHexString(qnum);
    }

    /** "Ctrl+Alt+Del"; {@code mouse} holds the names of the left, middle and right button. */
    public static String of(InputAction a, String[] mouse) {
        if (a == null) return "—";
        if (a.mouse != 0) {
            return mouse[a.mouse == InputAction.MOUSE_LEFT ? 0
                    : a.mouse == InputAction.MOUSE_MIDDLE ? 1 : 2];
        }
        StringBuilder sb = new StringBuilder();
        for (int k : a.keys) {
            if (sb.length() > 0) sb.append('+');
            sb.append(of(k));
        }
        return sb.toString();
    }
}
