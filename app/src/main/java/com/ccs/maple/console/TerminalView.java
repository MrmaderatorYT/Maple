package com.ccs.maple.console;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.nio.charset.StandardCharsets;

/** Draws a {@link TerminalEmulator} and turns keys into the bytes a terminal sends. */
public final class TerminalView extends View {

    public interface Output {
        void send(byte[] data);
    }

    public interface Callback {
        void onTerminalTapped();

        void onStickyCtrlChanged(boolean on);
    }

    private static final int[] PALETTE = {
            0xFF000000, 0xFFCD3131, 0xFF0DBC79, 0xFFE5E510, 0xFF2472C8, 0xFFBC3FBC, 0xFF11A8CD,
            0xFFE5E5E5, 0xFF666666, 0xFFF14C4C, 0xFF23D18B, 0xFFF5F543, 0xFF3B8EEA, 0xFFD670D6,
            0xFF29B8DB, 0xFFFFFFFF
    };
    private static final int FOREGROUND = 0xFFE6E6E6;
    private static final int BACKGROUND = 0xFF101012;

    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint();
    private final int touchSlop;
    private TerminalEmulator term;
    private Output output;
    private Callback callback;
    private char[] lineChars = new char[0];
    private int[] lineAttrs = new int[0];
    private float cellW = 1;
    private float cellH = 1;
    private float baseline;
    private int scrollBack;
    private float scrollAcc;
    private float downY;
    private float lastY;
    private boolean moved;
    private boolean stickyCtrl;

    public TerminalView(Context context) {
        super(context);
        text.setTypeface(Typeface.MONOSPACE);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    public void attach(TerminalEmulator terminal, Output out, Callback cb) {
        term = terminal;
        output = out;
        callback = cb;
        lineChars = new char[terminal.cols()];
        lineAttrs = new int[terminal.cols()];
        requestLayout();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (term == null || w <= 0) return;
        // The widest text size at which a full line still fits.
        text.setTextSize(100f);
        float per = text.measureText("M");
        text.setTextSize(100f * (w / (per * term.cols())));
        cellW = w / (float) term.cols();
        Paint.FontMetrics fm = text.getFontMetrics();
        cellH = (float) Math.ceil(fm.descent - fm.ascent);
        baseline = -fm.ascent;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    protected void onDraw(Canvas canvas) {
        canvas.drawColor(BACKGROUND);
        TerminalEmulator t = term;
        if (t == null) return;
        int visible = Math.max(1, (int) (getHeight() / cellH));
        int first;
        if (visible >= t.rows()) {
            first = 0;
        } else {
            // Not everything fits (the keyboard is up): keep the cursor line in view.
            first = Math.max(0, Math.min(t.rows() - visible, t.cursorY() - visible + 1));
        }
        scrollBack = Math.max(0, Math.min(scrollBack, t.historySize()));
        first -= scrollBack;
        int cols = t.cols();
        for (int i = 0; i < visible && first + i < t.rows(); i++) {
            int row = first + i;
            t.copyLine(row, lineChars, lineAttrs);
            float y = i * cellH;
            for (int x = 0; x < cols; x++) {
                int a = lineAttrs[x];
                int fg = a & 0x1F;
                int bg = (a >> 5) & 0x1F;
                boolean reverse = (a & TerminalEmulator.ATTR_REVERSE) != 0;
                boolean bold = (a & TerminalEmulator.ATTR_BOLD) != 0;
                int fgColor = fg == TerminalEmulator.COLOR_DEFAULT ? FOREGROUND
                        : PALETTE[bold && fg < 8 ? fg + 8 : fg];
                int bgColor = bg == TerminalEmulator.COLOR_DEFAULT ? BACKGROUND : PALETTE[bg];
                if (reverse) {
                    int swap = fgColor;
                    fgColor = bgColor;
                    bgColor = swap;
                }
                boolean cursor = scrollBack == 0 && t.cursorVisible() && row == t.cursorY()
                        && x == t.cursorX();
                if (cursor) {
                    bgColor = FOREGROUND;
                    fgColor = BACKGROUND;
                }
                if (bgColor != BACKGROUND) {
                    fill.setColor(bgColor);
                    canvas.drawRect(x * cellW, y, (x + 1) * cellW, y + cellH, fill);
                }
                char ch = lineChars[x];
                if (ch != ' ' && ch != 0) {
                    text.setColor(fgColor);
                    text.setFakeBoldText(bold);
                    text.setUnderlineText((a & TerminalEmulator.ATTR_UNDERLINE) != 0);
                    canvas.drawText(lineChars, x, 1, x * cellW, y + baseline, text);
                }
            }
        }
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = lastY = ev.getY();
                moved = false;
                scrollAcc = 0;
                break;
            case MotionEvent.ACTION_MOVE:
                if (!moved && Math.abs(ev.getY() - downY) > touchSlop) moved = true;
                if (moved && term != null) {
                    scrollAcc += ev.getY() - lastY;
                    int lines = (int) (scrollAcc / cellH);
                    if (lines != 0) {
                        scrollAcc -= lines * cellH;
                        scrollBack = Math.max(0, Math.min(term.historySize(), scrollBack + lines));
                        invalidate();
                    }
                }
                lastY = ev.getY();
                break;
            case MotionEvent.ACTION_UP:
                if (!moved) {
                    requestFocus();
                    if (callback != null) callback.onTerminalTapped();
                }
                break;
            default:
                break;
        }
        return true;
    }

    // ------------------------------------------------------------------ keys

    public void toggleStickyCtrl() {
        stickyCtrl = !stickyCtrl;
        if (callback != null) callback.onStickyCtrlChanged(stickyCtrl);
    }

    private void clearSticky() {
        if (!stickyCtrl) return;
        stickyCtrl = false;
        if (callback != null) callback.onStickyCtrlChanged(false);
    }

    /** Sends raw bytes and jumps back to the live screen. */
    public void send(byte[] data) {
        if (output == null || data == null || data.length == 0) return;
        scrollBack = 0;
        output.send(data);
        invalidate();
    }

    public void sendEscape(String sequence) {
        send(sequence.getBytes(StandardCharsets.US_ASCII));
        clearSticky();
    }

    /** Sends typed or pasted text; an armed Ctrl turns the first letter into a control code. */
    public void sendText(CharSequence s) {
        if (s == null || s.length() == 0) return;
        String str = s.toString().replace("\r\n", "\r").replace('\n', '\r');
        if (stickyCtrl) {
            int c = control(str.charAt(0));
            clearSticky();
            if (c >= 0) {
                send(new byte[]{(byte) c});
                str = str.substring(1);
                if (str.isEmpty()) return;
            }
        }
        send(str.getBytes(StandardCharsets.UTF_8));
    }

    /** The control code for a key (Ctrl+C is 3), or -1 if there is none. */
    static int control(int ch) {
        if (ch >= 'a' && ch <= 'z') return ch - 'a' + 1;
        if (ch >= '@' && ch <= '_') return ch - '@';
        if (ch == ' ') return 0;
        if (ch == '?') return 0x7f;
        return -1;
    }

    /** The bytes a terminal sends for a special key, or null for ordinary keys. */
    static String sequenceFor(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                return "\r";
            case KeyEvent.KEYCODE_DEL:
                return "\u007f";
            case KeyEvent.KEYCODE_TAB:
                return "\t";
            case KeyEvent.KEYCODE_ESCAPE:
                return "\u001b";
            case KeyEvent.KEYCODE_DPAD_UP:
                return "\u001b[A";
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return "\u001b[B";
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return "\u001b[C";
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return "\u001b[D";
            case KeyEvent.KEYCODE_MOVE_HOME:
                return "\u001b[H";
            case KeyEvent.KEYCODE_MOVE_END:
                return "\u001b[F";
            case KeyEvent.KEYCODE_INSERT:
                return "\u001b[2~";
            case KeyEvent.KEYCODE_FORWARD_DEL:
                return "\u001b[3~";
            case KeyEvent.KEYCODE_PAGE_UP:
                return "\u001b[5~";
            case KeyEvent.KEYCODE_PAGE_DOWN:
                return "\u001b[6~";
            case KeyEvent.KEYCODE_F1:
                return "\u001bOP";
            case KeyEvent.KEYCODE_F2:
                return "\u001bOQ";
            case KeyEvent.KEYCODE_F3:
                return "\u001bOR";
            case KeyEvent.KEYCODE_F4:
                return "\u001bOS";
            case KeyEvent.KEYCODE_F5:
                return "\u001b[15~";
            case KeyEvent.KEYCODE_F6:
                return "\u001b[17~";
            case KeyEvent.KEYCODE_F7:
                return "\u001b[18~";
            case KeyEvent.KEYCODE_F8:
                return "\u001b[19~";
            case KeyEvent.KEYCODE_F9:
                return "\u001b[20~";
            case KeyEvent.KEYCODE_F10:
                return "\u001b[21~";
            case KeyEvent.KEYCODE_F11:
                return "\u001b[23~";
            case KeyEvent.KEYCODE_F12:
                return "\u001b[24~";
            default:
                return null;
        }
    }

    /** Handles a hardware or IME key event; returns false if the terminal has no use for it. */
    public boolean handleKey(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return false;
        }
        if (event.getAction() != KeyEvent.ACTION_DOWN) return KeyEvent.isModifierKey(code)
                || sequenceFor(code) != null || event.getUnicodeChar() != 0;
        if (KeyEvent.isModifierKey(code)) return true;
        String seq = sequenceFor(code);
        if (seq != null) {
            sendEscape(seq);
            return true;
        }
        boolean ctrl = event.isCtrlPressed() || stickyCtrl;
        int ch = event.getUnicodeChar(event.getMetaState()
                & ~(KeyEvent.META_CTRL_MASK | KeyEvent.META_ALT_MASK));
        if (ch == 0) return false;
        byte[] bytes;
        int c = ctrl ? control(Character.toLowerCase(ch)) : -1;
        if (c >= 0) {
            bytes = new byte[]{(byte) c};
        } else {
            bytes = new String(Character.toChars(ch)).getBytes(StandardCharsets.UTF_8);
        }
        if (event.isAltPressed()) {
            byte[] withEsc = new byte[bytes.length + 1];
            withEsc[0] = 0x1b;
            System.arraycopy(bytes, 0, withEsc, 1, bytes.length);
            bytes = withEsc;
        }
        clearSticky();
        send(bytes);
        return true;
    }

    @Override
    public boolean onCheckIsTextEditor() {
        return true;
    }

    @Override
    public InputConnection onCreateInputConnection(EditorInfo outAttrs) {
        // TYPE_NULL asks the keyboard app for plain key presses. With a text type, it takes
        // some keys of a physical keyboard for itself and hands them back later as text, so
        // fast typing arrives out of order.
        outAttrs.inputType = InputType.TYPE_NULL;
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN
                | EditorInfo.IME_ACTION_NONE;
        return new BaseInputConnection(this, false) {
            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                sendText(text);
                return true;
            }

            @Override
            public boolean deleteSurroundingText(int beforeLength, int afterLength) {
                for (int i = 0; i < Math.max(1, beforeLength); i++) send(new byte[]{0x7f});
                return true;
            }

            @Override
            public boolean sendKeyEvent(KeyEvent event) {
                return handleKey(event);
            }

            @Override
            public boolean performEditorAction(int actionCode) {
                send(new byte[]{'\r'});
                return true;
            }
        };
    }
}
