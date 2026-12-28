package com.ccs.maple.display;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ccs.maple.model.InputAction;
import com.ccs.maple.model.PadButton;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class ButtonInputTest {
    private final StringBuilder log = new StringBuilder();
    private final InputMapper mapper = new InputMapper(new InputMapper.Target() {
        @Override
        public void holdKey(int qnum, boolean down) {
            log.append(down ? '+' : '-').append(KeyNames.of(qnum)).append(' ');
        }

        @Override
        public void holdMouse(int button, boolean down) {
            log.append(down ? "+m" : "-m").append(button).append(' ');
        }
    }, null);

    private static final InputAction COPY = InputAction.key(Keymap.CTRL, Keymap.qnum(31));

    @Test
    public void actionsSurviveStorage() {
        InputAction click = InputAction.mouse(InputAction.MOUSE_RIGHT);
        assertEquals(COPY, InputAction.parse(COPY.toString()));
        assertEquals("key:1d+2e", COPY.toString());
        assertEquals(click, InputAction.parse(click.toString()));
        for (String bad : new String[]{null, "", "key:", "key:zz", "key:0", "key:1ff", "mouse:3",
                "mouse:", "key:1+2+3+4+5", "other"}) {
            assertNull(bad, InputAction.parse(bad));
        }
    }

    @Test
    public void chordIsReleasedInReverse() {
        mapper.press("a", COPY);
        mapper.press("a", COPY); // the same finger again
        mapper.release("a");
        mapper.release("a");
        assertEquals("+Ctrl +C -C -Ctrl ", log.toString());
    }

    @Test
    public void sharedKeyStaysDownUntilTheLastButtonIsUp() {
        mapper.press("stick", InputAction.key(Keymap.CTRL));
        mapper.press("pad", COPY);
        mapper.release("stick");
        assertEquals("+Ctrl +C ", log.toString());
        mapper.release("pad");
        assertEquals("+Ctrl +C -C -Ctrl ", log.toString());
    }

    @Test
    public void releaseAllLetsGoOfEverythingOnce() {
        mapper.press("a", InputAction.key(Keymap.SPACE));
        mapper.press("b", InputAction.mouse(InputAction.MOUSE_LEFT));
        mapper.releaseAll();
        String after = log.toString();
        assertTrue(after, after.contains("-Space ") && after.contains("-m1 "));
        mapper.release("a");
        mapper.releaseAll();
        assertEquals(after, log.toString());
    }

    @Test
    public void gamepadKeepsOnlyDifferencesFromDefaults() {
        Map<String, String> changes = new HashMap<>();
        assertEquals(InputAction.key(Keymap.CTRL), GamepadMap.action(changes, "A"));
        assertNull(GamepadMap.action(changes, "L3"));
        GamepadMap.assign(changes, "A", InputAction.key(Keymap.ENTER));
        assertEquals(InputAction.key(Keymap.ENTER), GamepadMap.action(changes, "A"));
        GamepadMap.assign(changes, "B", null);
        assertNull(GamepadMap.action(changes, "B"));
        assertEquals(2, changes.size());
        GamepadMap.assign(changes, "A", InputAction.key(Keymap.CTRL));
        GamepadMap.assign(changes, "B", InputAction.key(Keymap.ALT));
        GamepadMap.assign(changes, "L3", null);
        assertTrue(changes.isEmpty());
    }

    @Test
    public void stickHasHysteresisAndDeadZone() {
        assertFalse(GamepadMap.pushed(0.45f, false));
        assertTrue(GamepadMap.pushed(0.45f, true));
        assertFalse(GamepadMap.pushed(0.3f, true));
        assertEquals(0f, GamepadMap.pointerSpeed(0.1f), 0);
        assertEquals(1f, GamepadMap.pointerSpeed(1f), 0.001f);
        assertEquals(-1f, GamepadMap.pointerSpeed(-1f), 0.001f);
    }

    @Test
    public void everyAssignableKeyExists() {
        for (int k : KeyNames.keys()) assertTrue(KeyNames.of(k), k > 0 && k <= 0xff);
    }

    @Test
    public void buttonsStayNearTheirCornerWhenTheScreenTurns() {
        int stored = PadButton.store(1200, 1280);
        assertEquals(-80, stored);
        assertEquals(1200, PadButton.place(stored, 1280, 56));
        assertEquals(720, PadButton.place(stored, 800, 56));
        assertEquals(100, PadButton.place(PadButton.store(100, 1280), 800, 56));
        // Never outside, even on a much smaller screen or if dragged past the edge.
        assertEquals(28, PadButton.place(PadButton.store(-50, 800), 800, 56));
        assertEquals(772, PadButton.place(PadButton.store(900, 800), 800, 56));
        assertEquals(172, PadButton.place(500, 200, 56));
    }
}
