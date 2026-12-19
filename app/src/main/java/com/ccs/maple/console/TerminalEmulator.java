package com.ccs.maple.console;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * A small VT100/xterm-style terminal: enough for a shell, text editors, {@code top} and the
 * text-mode installers that run on a serial console. It keeps a fixed grid plus scrollback and
 * knows nothing about Android, so it can be tested on its own.
 */
public final class TerminalEmulator {

    public interface Listener {
        /** The screen contents or cursor changed. */
        void onScreenChanged();

        /** Bytes the terminal wants to send back (answers to status queries). */
        void onReply(byte[] data);
    }

    /** Cell attribute layout: bits 0-4 foreground, 5-9 background, then flags. */
    public static final int COLOR_DEFAULT = 16;
    public static final int ATTR_BOLD = 1 << 10;
    public static final int ATTR_REVERSE = 1 << 11;
    public static final int ATTR_UNDERLINE = 1 << 12;
    public static final int DEFAULT_ATTR = COLOR_DEFAULT | (COLOR_DEFAULT << 5);

    private static final int MAX_SCROLLBACK = 2000;
    private static final int GROUND = 0, ESC = 1, CSI = 2, OSC = 3, OSC_ESC = 4, SKIP_ONE = 5;

    private final int cols;
    private final int rows;
    private char[][] chars;
    private int[][] attrs;
    private final ArrayList<char[]> historyChars = new ArrayList<>();
    private final ArrayList<int[]> historyAttrs = new ArrayList<>();

    private int cx;
    private int cy;
    private int savedX;
    private int savedY;
    private int savedAttr = DEFAULT_ATTR;
    private int top;
    private int bottom;
    private int attr = DEFAULT_ATTR;
    private boolean wrapPending;
    private boolean cursorVisible = true;
    private boolean lineDrawing;

    private int state = GROUND;
    private final StringBuilder params = new StringBuilder();
    private int utfRemaining;
    private int utfCode;
    private volatile Listener listener;

    public TerminalEmulator(int cols, int rows) {
        this.cols = cols;
        this.rows = rows;
        chars = new char[rows][cols];
        attrs = new int[rows][cols];
        for (int y = 0; y < rows; y++) clearLine(y, 0, cols);
        bottom = rows - 1;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public int cols() {
        return cols;
    }

    public int rows() {
        return rows;
    }

    public synchronized int cursorX() {
        return Math.min(cx, cols - 1);
    }

    public synchronized int cursorY() {
        return cy;
    }

    public synchronized boolean cursorVisible() {
        return cursorVisible;
    }

    /** Number of lines that have scrolled off the top. */
    public synchronized int historySize() {
        return historyChars.size();
    }

    /**
     * Copies one line for drawing. Rows 0..rows-1 are the screen; negative rows reach back
     * into the scrollback (-1 is the line just above the screen).
     */
    public synchronized void copyLine(int row, char[] outChars, int[] outAttrs) {
        char[] c;
        int[] a;
        if (row >= 0) {
            c = chars[row];
            a = attrs[row];
        } else {
            int index = historyChars.size() + row;
            if (index < 0) {
                Arrays.fill(outChars, ' ');
                Arrays.fill(outAttrs, DEFAULT_ATTR);
                return;
            }
            c = historyChars.get(index);
            a = historyAttrs.get(index);
        }
        System.arraycopy(c, 0, outChars, 0, cols);
        System.arraycopy(a, 0, outAttrs, 0, cols);
    }

    /** The text of a screen row, without trailing spaces. */
    public synchronized String lineText(int row) {
        String s = new String(chars[row]);
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == ' ') end--;
        return s.substring(0, end);
    }

    // ------------------------------------------------------------------ input from the guest

    public void feed(byte[] data, int off, int len) {
        synchronized (this) {
            for (int i = off; i < off + len; i++) decode(data[i] & 0xFF);
        }
        Listener l = listener;
        if (l != null) l.onScreenChanged();
    }

    private void decode(int b) {
        if (utfRemaining > 0) {
            if ((b & 0xC0) == 0x80) {
                utfCode = (utfCode << 6) | (b & 0x3F);
                if (--utfRemaining == 0) process(utfCode);
                return;
            }
            utfRemaining = 0; // malformed sequence: fall through and treat b on its own
        }
        if (b < 0x80) {
            process(b);
        } else if ((b & 0xE0) == 0xC0) {
            utfCode = b & 0x1F;
            utfRemaining = 1;
        } else if ((b & 0xF0) == 0xE0) {
            utfCode = b & 0x0F;
            utfRemaining = 2;
        } else if ((b & 0xF8) == 0xF0) {
            utfCode = b & 0x07;
            utfRemaining = 3;
        } else {
            process(0xFFFD);
        }
    }

    private void process(int ch) {
        switch (state) {
            case ESC:
                escape(ch);
                return;
            case CSI:
                if (ch >= 0x40 && ch <= 0x7E) {
                    state = GROUND;
                    csi((char) ch);
                } else if (ch == 0x1B) {
                    state = ESC;
                } else if (ch >= 0x20) {
                    if (params.length() < 64) params.append((char) ch);
                } else {
                    control(ch);
                }
                return;
            case OSC:
                if (ch == 0x07) state = GROUND;
                else if (ch == 0x1B) state = OSC_ESC;
                return;
            case OSC_ESC:
                state = GROUND; // ESC \ ends the string
                return;
            case SKIP_ONE:
                state = GROUND;
                if (params.length() > 0 && params.charAt(0) == '(') lineDrawing = ch == '0';
                return;
            default:
                break;
        }
        if (ch == 0x1B) {
            state = ESC;
        } else if (ch < 0x20 || ch == 0x7F) {
            control(ch);
        } else {
            put(ch);
        }
    }

    private void control(int ch) {
        switch (ch) {
            case '\r':
                cx = 0;
                wrapPending = false;
                break;
            case '\n':
            case 0x0B:
            case 0x0C:
                lineFeed();
                break;
            case '\b':
                if (cx > 0) cx--;
                wrapPending = false;
                break;
            case '\t':
                cx = Math.min(cols - 1, (cx / 8 + 1) * 8);
                wrapPending = false;
                break;
            case 0x0E:
                lineDrawing = true;
                break;
            case 0x0F:
                lineDrawing = false;
                break;
            default:
                break; // bell and the rest are ignored
        }
    }

    private void escape(int ch) {
        state = GROUND;
        switch (ch) {
            case '[':
                params.setLength(0);
                state = CSI;
                break;
            case ']':
            case 'P':
            case '^':
            case '_':
                state = OSC;
                break;
            case '(':
            case ')':
            case '*':
            case '+':
            case '#':
            case '%':
                params.setLength(0);
                params.append((char) ch);
                state = SKIP_ONE;
                break;
            case '7':
                savedX = cx;
                savedY = cy;
                savedAttr = attr;
                break;
            case '8':
                cx = savedX;
                cy = savedY;
                attr = savedAttr;
                wrapPending = false;
                break;
            case 'D':
                lineFeed();
                break;
            case 'E':
                cx = 0;
                lineFeed();
                break;
            case 'M':
                reverseIndex();
                break;
            case 'c':
                reset();
                break;
            default:
                break;
        }
    }

    private void reset() {
        for (int y = 0; y < rows; y++) clearLine(y, 0, cols);
        cx = 0;
        cy = 0;
        top = 0;
        bottom = rows - 1;
        attr = DEFAULT_ATTR;
        wrapPending = false;
        cursorVisible = true;
        lineDrawing = false;
    }

    private int param(int[] p, int index, int def) {
        return index < p.length && p[index] > 0 ? p[index] : def;
    }

    private void csi(char cmd) {
        String raw = params.toString();
        boolean priv = raw.startsWith("?");
        if (priv || raw.startsWith(">") || raw.startsWith("=")) raw = raw.substring(1);
        String[] parts = raw.isEmpty() ? new String[0] : raw.split(";", -1);
        int[] p = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                p[i] = parts[i].isEmpty() ? 0 : Integer.parseInt(parts[i].replaceAll("[^0-9]", ""));
            } catch (NumberFormatException e) {
                p[i] = 0;
            }
        }
        wrapPending = false;
        switch (cmd) {
            case 'A':
                cy = Math.max(cy >= top ? top : 0, cy - param(p, 0, 1));
                break;
            case 'B':
            case 'e':
                cy = Math.min(cy <= bottom ? bottom : rows - 1, cy + param(p, 0, 1));
                break;
            case 'C':
            case 'a':
                cx = Math.min(cols - 1, cx + param(p, 0, 1));
                break;
            case 'D':
                cx = Math.max(0, Math.min(cx, cols - 1) - param(p, 0, 1));
                break;
            case 'E':
                cx = 0;
                cy = Math.min(rows - 1, cy + param(p, 0, 1));
                break;
            case 'F':
                cx = 0;
                cy = Math.max(0, cy - param(p, 0, 1));
                break;
            case 'G':
            case '`':
                cx = clamp(param(p, 0, 1) - 1, 0, cols - 1);
                break;
            case 'd':
                cy = clamp(param(p, 0, 1) - 1, 0, rows - 1);
                break;
            case 'H':
            case 'f':
                cy = clamp(param(p, 0, 1) - 1, 0, rows - 1);
                cx = clamp(param(p, 1, 1) - 1, 0, cols - 1);
                break;
            case 'J':
                eraseDisplay(p.length > 0 ? p[0] : 0);
                break;
            case 'K':
                eraseLine(p.length > 0 ? p[0] : 0);
                break;
            case 'L':
                insertLines(param(p, 0, 1));
                break;
            case 'M':
                deleteLines(param(p, 0, 1));
                break;
            case 'P':
                deleteChars(param(p, 0, 1));
                break;
            case '@':
                insertChars(param(p, 0, 1));
                break;
            case 'X':
                clearLine(cy, Math.min(cx, cols - 1), Math.min(cols, cx + param(p, 0, 1)));
                break;
            case 'S':
                for (int i = param(p, 0, 1); i > 0; i--) scrollUp();
                break;
            case 'T':
                for (int i = param(p, 0, 1); i > 0; i--) scrollDown();
                break;
            case 'm':
                sgr(p);
                break;
            case 'r':
                top = clamp(param(p, 0, 1) - 1, 0, rows - 1);
                bottom = clamp(param(p, 1, rows) - 1, 0, rows - 1);
                if (top >= bottom) {
                    top = 0;
                    bottom = rows - 1;
                }
                cx = 0;
                cy = 0;
                break;
            case 's':
                savedX = cx;
                savedY = cy;
                break;
            case 'u':
                cx = savedX;
                cy = savedY;
                break;
            case 'h':
            case 'l':
                if (priv) {
                    for (int v : p) {
                        if (v == 25) cursorVisible = cmd == 'h';
                        if (v == 1049 || v == 47 || v == 1047) {
                            // No separate alternate screen: start it, and leave it, blank.
                            eraseDisplay(2);
                            cx = 0;
                            cy = 0;
                        }
                    }
                }
                break;
            case 'n':
                if (!priv && p.length > 0 && p[0] == 6) {
                    reply("\u001b[" + (cy + 1) + ";" + (Math.min(cx, cols - 1) + 1) + "R");
                } else if (!priv && p.length > 0 && p[0] == 5) {
                    reply("\u001b[0n");
                }
                break;
            case 'c':
                if (!raw.equals(params.toString()) && !priv) break; // secondary DA: no answer
                reply("\u001b[?6c");
                break;
            default:
                break;
        }
    }

    private void reply(String s) {
        Listener l = listener;
        if (l != null) l.onReply(s.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void sgr(int[] p) {
        if (p.length == 0) {
            attr = DEFAULT_ATTR;
            return;
        }
        for (int i = 0; i < p.length; i++) {
            int v = p[i];
            if (v == 0) {
                attr = DEFAULT_ATTR;
            } else if (v == 1) {
                attr |= ATTR_BOLD;
            } else if (v == 4) {
                attr |= ATTR_UNDERLINE;
            } else if (v == 7) {
                attr |= ATTR_REVERSE;
            } else if (v == 22) {
                attr &= ~ATTR_BOLD;
            } else if (v == 24) {
                attr &= ~ATTR_UNDERLINE;
            } else if (v == 27) {
                attr &= ~ATTR_REVERSE;
            } else if (v >= 30 && v <= 37) {
                setFg(v - 30);
            } else if (v == 39) {
                setFg(COLOR_DEFAULT);
            } else if (v >= 40 && v <= 47) {
                setBg(v - 40);
            } else if (v == 49) {
                setBg(COLOR_DEFAULT);
            } else if (v >= 90 && v <= 97) {
                setFg(v - 90 + 8);
            } else if (v >= 100 && v <= 107) {
                setBg(v - 100 + 8);
            } else if (v == 38 || v == 48) {
                // 256-colour and true-colour forms: map to the nearest of the 16 colours.
                int color = COLOR_DEFAULT;
                if (i + 2 < p.length && p[i + 1] == 5) {
                    int n = p[i + 2];
                    color = n < 16 ? n : n >= 232 ? (n > 243 ? 15 : 8) : 7;
                    i += 2;
                } else if (i + 4 < p.length && p[i + 1] == 2) {
                    int r = p[i + 2], g = p[i + 3], b = p[i + 4];
                    color = (r > 127 ? 1 : 0) | (g > 127 ? 2 : 0) | (b > 127 ? 4 : 0);
                    i += 4;
                }
                if (v == 38) setFg(color);
                else setBg(color);
            }
        }
    }

    private void setFg(int c) {
        attr = (attr & ~0x1F) | c;
    }

    private void setBg(int c) {
        attr = (attr & ~(0x1F << 5)) | (c << 5);
    }

    // ------------------------------------------------------------------ screen operations

    private void put(int code) {
        char ch = code > 0xFFFF ? '�' : (char) code;
        if (lineDrawing) ch = drawing(ch);
        if (wrapPending) {
            cx = 0;
            lineFeed();
            wrapPending = false;
        }
        if (cx >= cols) cx = cols - 1;
        chars[cy][cx] = ch;
        attrs[cy][cx] = attr;
        if (cx == cols - 1) {
            wrapPending = true;
        } else {
            cx++;
        }
    }

    /** DEC special graphics, used by text-mode dialogs for boxes. */
    private static char drawing(char ch) {
        switch (ch) {
            case 'j':
                return '┘';
            case 'k':
                return '┐';
            case 'l':
                return '┌';
            case 'm':
                return '└';
            case 'n':
                return '┼';
            case 'q':
                return '─';
            case 't':
                return '├';
            case 'u':
                return '┤';
            case 'v':
                return '┴';
            case 'w':
                return '┬';
            case 'x':
                return '│';
            case 'a':
                return '▒';
            case '`':
                return '◆';
            case '~':
                return '·';
            default:
                return ch;
        }
    }

    private void lineFeed() {
        if (cy == bottom) {
            scrollUp();
        } else if (cy < rows - 1) {
            cy++;
        }
    }

    private void reverseIndex() {
        if (cy == top) {
            scrollDown();
        } else if (cy > 0) {
            cy--;
        }
    }

    private void scrollUp() {
        if (top == 0) {
            historyChars.add(chars[0]);
            historyAttrs.add(attrs[0]);
            if (historyChars.size() > MAX_SCROLLBACK) {
                historyChars.remove(0);
                historyAttrs.remove(0);
            }
        }
        for (int y = top; y < bottom; y++) {
            chars[y] = chars[y + 1];
            attrs[y] = attrs[y + 1];
        }
        chars[bottom] = new char[cols];
        attrs[bottom] = new int[cols];
        clearLine(bottom, 0, cols);
    }

    private void scrollDown() {
        for (int y = bottom; y > top; y--) {
            chars[y] = chars[y - 1];
            attrs[y] = attrs[y - 1];
        }
        chars[top] = new char[cols];
        attrs[top] = new int[cols];
        clearLine(top, 0, cols);
    }

    private void insertLines(int n) {
        if (cy < top || cy > bottom) return;
        int savedTop = top;
        top = cy;
        for (int i = 0; i < n && i <= bottom - cy; i++) scrollDown();
        top = savedTop;
    }

    private void deleteLines(int n) {
        if (cy < top || cy > bottom) return;
        int savedTop = top;
        top = cy;
        // Lines removed here are not history: keep them out of the scrollback.
        for (int i = 0; i < n && i <= bottom - cy; i++) {
            for (int y = top; y < bottom; y++) {
                chars[y] = chars[y + 1];
                attrs[y] = attrs[y + 1];
            }
            chars[bottom] = new char[cols];
            attrs[bottom] = new int[cols];
            clearLine(bottom, 0, cols);
        }
        top = savedTop;
    }

    private void deleteChars(int n) {
        int x = Math.min(cx, cols - 1);
        n = Math.min(n, cols - x);
        System.arraycopy(chars[cy], x + n, chars[cy], x, cols - x - n);
        System.arraycopy(attrs[cy], x + n, attrs[cy], x, cols - x - n);
        clearLine(cy, cols - n, cols);
    }

    private void insertChars(int n) {
        int x = Math.min(cx, cols - 1);
        n = Math.min(n, cols - x);
        System.arraycopy(chars[cy], x, chars[cy], x + n, cols - x - n);
        System.arraycopy(attrs[cy], x, attrs[cy], x + n, cols - x - n);
        clearLine(cy, x, x + n);
    }

    private void clearLine(int y, int from, int to) {
        Arrays.fill(chars[y], from, to, ' ');
        Arrays.fill(attrs[y], from, to, attr & (0x1F << 5) | COLOR_DEFAULT);
    }

    private void eraseLine(int mode) {
        int x = Math.min(cx, cols - 1);
        if (mode == 0) clearLine(cy, x, cols);
        else if (mode == 1) clearLine(cy, 0, x + 1);
        else clearLine(cy, 0, cols);
    }

    private void eraseDisplay(int mode) {
        if (mode == 0) {
            eraseLine(0);
            for (int y = cy + 1; y < rows; y++) clearLine(y, 0, cols);
        } else if (mode == 1) {
            eraseLine(1);
            for (int y = 0; y < cy; y++) clearLine(y, 0, cols);
        } else {
            for (int y = 0; y < rows; y++) clearLine(y, 0, cols);
            if (mode == 3) {
                historyChars.clear();
                historyAttrs.clear();
            }
        }
    }
}
