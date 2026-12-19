package com.ccs.maple.console;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class TerminalEmulatorTest {
    private TerminalEmulator t;
    private final List<String> replies = new ArrayList<>();

    @Before
    public void setUp() {
        t = new TerminalEmulator(20, 5);
        t.setListener(new TerminalEmulator.Listener() {
            @Override
            public void onScreenChanged() {
            }

            @Override
            public void onReply(byte[] data) {
                replies.add(new String(data, StandardCharsets.US_ASCII));
            }
        });
    }

    private void feed(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        t.feed(b, 0, b.length);
    }

    @Test
    public void plainTextAndNewlines() {
        feed("login: root\r\n# ");
        assertEquals("login: root", t.lineText(0));
        assertEquals("#", t.lineText(1));
        assertEquals(2, t.cursorX());
        assertEquals(1, t.cursorY());
    }

    @Test
    public void longLineWrapsToTheNextRow() {
        feed("abcdefghijklmnopqrstUVW");
        assertEquals("abcdefghijklmnopqrst", t.lineText(0));
        assertEquals("UVW", t.lineText(1));
    }

    @Test
    public void outputPastTheBottomScrollsIntoHistory() {
        for (int i = 1; i <= 7; i++) feed("line " + i + "\r\n");
        assertEquals("line 4", t.lineText(0));
        assertEquals("line 7", t.lineText(3));
        assertEquals(3, t.historySize());
        char[] c = new char[20];
        int[] a = new int[20];
        t.copyLine(-1, c, a);
        assertEquals("line 3", new String(c).trim());
        t.copyLine(-3, c, a);
        assertEquals("line 1", new String(c).trim());
    }

    @Test
    public void cursorPositioningAndErase() {
        feed("AAAAAAAAAA\r\nBBBBBBBBBB\r\nCCCCCCCCCC");
        feed("\u001b[2;4H"); // row 2, column 4
        feed("\u001b[K");    // erase to end of line
        assertEquals("BBB", t.lineText(1));
        feed("\u001b[1;1HX");
        assertEquals("XAAAAAAAAA", t.lineText(0));
        feed("\u001b[2J");
        assertEquals("", t.lineText(0));
        assertEquals("", t.lineText(2));
    }

    @Test
    public void backspaceOverwritesLikeAShell() {
        feed("lss\b \b -la");
        assertEquals("ls -la", t.lineText(0));
    }

    @Test
    public void utf8SplitAcrossReadsIsDecoded() {
        byte[] b = "Привіт".getBytes(StandardCharsets.UTF_8);
        t.feed(b, 0, 3); // ends in the middle of a character
        t.feed(b, 3, b.length - 3);
        assertEquals("Привіт", t.lineText(0));
    }

    @Test
    public void coloursAndBoldAreRecordedPerCell() {
        feed("\u001b[1;31mERR\u001b[0m ok");
        char[] c = new char[20];
        int[] a = new int[20];
        t.copyLine(0, c, a);
        assertEquals(1, a[0] & 0x1F);
        assertTrue((a[0] & TerminalEmulator.ATTR_BOLD) != 0);
        assertEquals(TerminalEmulator.COLOR_DEFAULT, a[4] & 0x1F);
        assertFalse((a[4] & TerminalEmulator.ATTR_BOLD) != 0);
        assertEquals("ERR ok", t.lineText(0));
    }

    @Test
    public void scrollRegionKeepsStatusLineInPlace() {
        feed("title\r\n1\r\n2\r\n3\r\nstatus");
        feed("\u001b[2;4r");      // rows 2..4 scroll
        feed("\u001b[4;1H\n4");   // line feed at the bottom of the region
        assertEquals("title", t.lineText(0));
        assertEquals("2", t.lineText(1));
        assertEquals("3", t.lineText(2));
        assertEquals("4", t.lineText(3));
        assertEquals("status", t.lineText(4));
        assertEquals("region scrolling is not history", 0, t.historySize());
    }

    @Test
    public void insertAndDeleteCharacters() {
        feed("abcdef\u001b[1;3H\u001b[2@");
        assertEquals("ab  cdef", t.lineText(0));
        feed("\u001b[2P");
        assertEquals("abcdef", t.lineText(0));
        feed("\u001b[1P");
        assertEquals("abdef", t.lineText(0));
    }

    @Test
    public void answersCursorPositionQuery() {
        feed("abc\r\nde\u001b[6n");
        assertEquals(1, replies.size());
        assertEquals("\u001b[2;3R", replies.get(0));
    }

    @Test
    public void titleSequencesAndUnknownEscapesAreSwallowed() {
        feed("\u001b]0;window title\u0007A\u001b(BB\u001b[?2004hC");
        assertEquals("ABC", t.lineText(0));
    }

    @Test
    public void cursorVisibilityFollowsPrivateMode() {
        feed("\u001b[?25l");
        assertFalse(t.cursorVisible());
        feed("\u001b[?25h");
        assertTrue(t.cursorVisible());
    }

    @Test
    public void controlCodesForTerminalKeys() {
        assertEquals(3, TerminalView.control('c'));
        assertEquals(26, TerminalView.control('z'));
        assertEquals(27, TerminalView.control('['));
        assertEquals(-1, TerminalView.control('1'));
    }
}
