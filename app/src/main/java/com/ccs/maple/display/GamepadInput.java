package com.ccs.maple.display;

import android.view.Choreographer;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Turns gamepad events into guest input: buttons as assigned, the right stick as the mouse. */
public final class GamepadInput implements Choreographer.FrameCallback {
    /** Pointer speed with the stick fully pushed, in screen pixels per second. */
    private static final float MAX_SPEED = 1600f;

    private final VmDisplayView view;
    private final InputMapper mapper;
    private final Map<String, String> changes;
    private final Set<String> down = new HashSet<>();
    private float pointerX;
    private float pointerY;
    private long lastFrame;

    public GamepadInput(VmDisplayView view, InputMapper mapper, Map<String, String> changes) {
        this.view = view;
        this.mapper = mapper;
        this.changes = changes;
    }

    /** Returns true if the event came from a gamepad, whether or not the button does anything. */
    public boolean onKey(KeyEvent e) {
        int code = e.getKeyCode();
        boolean button = KeyEvent.isGamepadButton(code);
        if (!button && !(e.isFromSource(InputDevice.SOURCE_GAMEPAD)
                || e.isFromSource(InputDevice.SOURCE_JOYSTICK))) {
            return false;
        }
        String control = GamepadMap.control(code);
        if (control == null) return button;
        set(control, e.getAction() == KeyEvent.ACTION_DOWN);
        return true;
    }

    public boolean onMotion(MotionEvent e) {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK)
                || e.getActionMasked() != MotionEvent.ACTION_MOVE) {
            return false;
        }
        axis(e, MotionEvent.AXIS_HAT_X, GamepadMap.LEFT, GamepadMap.RIGHT);
        axis(e, MotionEvent.AXIS_HAT_Y, GamepadMap.UP, GamepadMap.DOWN);
        axis(e, MotionEvent.AXIS_X, GamepadMap.STICK_LEFT, GamepadMap.STICK_RIGHT);
        axis(e, MotionEvent.AXIS_Y, GamepadMap.STICK_UP, GamepadMap.STICK_DOWN);
        // Triggers are reported under either name, depending on the gamepad.
        trigger(e, GamepadMap.L2, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE);
        trigger(e, GamepadMap.R2, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);
        boolean moving = pointerX != 0 || pointerY != 0;
        pointerX = GamepadMap.pointerSpeed(e.getAxisValue(MotionEvent.AXIS_Z));
        pointerY = GamepadMap.pointerSpeed(e.getAxisValue(MotionEvent.AXIS_RZ));
        if (!moving && (pointerX != 0 || pointerY != 0)) {
            lastFrame = 0;
            Choreographer.getInstance().postFrameCallback(this);
        }
        return true;
    }

    private void axis(MotionEvent e, int axis, String negative, String positive) {
        // Without such an axis the D-pad sends keys, and a zero here would release them.
        if (!has(e, axis)) return;
        float value = e.getAxisValue(axis);
        set(negative, GamepadMap.pushed(-value, down.contains(negative)));
        set(positive, GamepadMap.pushed(value, down.contains(positive)));
    }

    private void trigger(MotionEvent e, String control, int axis, int otherAxis) {
        // Without such an axis the trigger is an ordinary button.
        if (!has(e, axis) && !has(e, otherAxis)) return;
        set(control, GamepadMap.pushed(Math.max(e.getAxisValue(axis), e.getAxisValue(otherAxis)),
                down.contains(control)));
    }

    private static boolean has(MotionEvent e, int axis) {
        InputDevice d = e.getDevice();
        return d == null || d.getMotionRange(axis) != null;
    }

    private void set(String control, boolean pressed) {
        if (pressed) {
            if (down.add(control)) mapper.press(control, GamepadMap.action(changes, control));
        } else if (down.remove(control)) {
            mapper.release(control);
        }
    }

    /** Moves the pointer for as long as the right stick is pushed. */
    @Override
    public void doFrame(long frameTimeNanos) {
        if (pointerX == 0 && pointerY == 0) return;
        if (lastFrame != 0) {
            float px = MAX_SPEED * Math.min(0.1f, (frameTimeNanos - lastFrame) / 1e9f);
            view.movePointer(pointerX * px, pointerY * px);
        }
        lastFrame = frameTimeNanos;
        Choreographer.getInstance().postFrameCallback(this);
    }

    /** Forgets what is pressed; to be called together with {@link InputMapper#releaseAll}. */
    public void reset() {
        down.clear();
        pointerX = 0;
        pointerY = 0;
    }
}
