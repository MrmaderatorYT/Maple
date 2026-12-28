package com.ccs.maple.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class SharedFolderTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static Fat32Image.Node file(Fat32Image.Node parent, String name, long size,
                                        long mtime) {
        Fat32Image.Node n = new Fat32Image.Node(name, false, size, mtime, null);
        parent.children.add(n);
        return n;
    }

    private static Fat32Image.Node tree() {
        Fat32Image.Node root = Fat32Image.Node.root();
        file(root, "a.txt", 5, 1000);
        Fat32Image.Node docs = new Fat32Image.Node("docs", true, 0, 0, null);
        root.children.add(docs);
        file(docs, "b.txt", 7, 2000);
        return root;
    }

    private static List<String> paths(List<Fat32Image.Entry> entries) {
        List<String> out = new ArrayList<>();
        for (Fat32Image.Entry e : entries) out.add(e.path);
        return out;
    }

    @Test
    public void signatureIsStableAndChangesWithTheFolder() {
        String base = SharedFolder.signature(tree(), false);
        assertEquals(base, SharedFolder.signature(tree(), false));

        Fat32Image.Node edited = tree();
        edited.children.set(0, new Fat32Image.Node("a.txt", false, 5, 1001, null));
        assertNotEquals("newer file", base, SharedFolder.signature(edited, false));

        Fat32Image.Node added = tree();
        file(added, "c.txt", 1, 1);
        assertNotEquals("new file", base, SharedFolder.signature(added, false));

        // A drive built read-only has no room for the guest to write into.
        assertNotEquals("write access", base, SharedFolder.signature(tree(), true));
    }

    @Test
    public void filesOf4GbOrMoreAreLeftOutAndReported() {
        Fat32Image.Node root = tree();
        file(root, "movie.mkv", 5L * 1024 * 1024 * 1024, 1);
        file((Fat32Image.Node) root.children.get(1), "dump.raw", Fat32Image.MAX_FILE_SIZE + 1, 1);
        file(root, "just-fits.bin", Fat32Image.MAX_FILE_SIZE, 1);
        List<String> skipped = new ArrayList<>();

        SharedFolder.dropOversized(root, "", skipped);

        assertEquals(Arrays.asList("docs/dump.raw", "movie.mkv"), sorted(skipped));
        assertEquals(12 + Fat32Image.MAX_FILE_SIZE, SharedFolder.totalSize(root));
    }

    private static List<String> sorted(List<String> in) {
        List<String> out = new ArrayList<>(in);
        java.util.Collections.sort(out);
        return out;
    }

    @Test
    public void changedReportsNewAndModifiedFilesOnly() throws Exception {
        // A real image stands in for "the drive before the guest ran".
        Fat32Image.Node root = tree();
        File image = tmp.newFile("share.img");
        List<Fat32Image.Entry> written = Fat32Image.create(image, root, 0, "MAPLE",
                n -> new ByteArrayInputStream(new byte[(int) n.size]));
        File snap = tmp.newFile("shared.snapshot");
        SharedFolder.writeSnapshot(snap, written);
        Map<String, long[]> before = SharedFolder.readSnapshot(snap);
        assertEquals(2, before.size());

        List<Fat32Image.Entry> now = new ArrayList<>();
        Fat32Image.Entry a = written.get(0);
        // Untouched, but the guest shows the name in another case.
        now.add(new Fat32Image.Entry("A.TXT", false, a.size, a.date, a.time, 3));
        // Same size, later write time.
        now.add(new Fat32Image.Entry("docs/b.txt", false, 7, a.date, a.time + 1, 4));
        now.add(new Fat32Image.Entry("docs", true, 0, 0, 0, 5));
        now.add(new Fat32Image.Entry("docs/new from guest.txt", false, 3, 1, 1, 6));

        assertEquals(Arrays.asList("docs/b.txt", "docs/new from guest.txt"),
                paths(SharedFolder.changed(before, now)));
    }

    @Test
    public void snapshotKeepsNamesWithSpacesAndUnicode() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        file(root, "Мій звіт final.txt", 4, 5000);
        File image = tmp.newFile("share.img");
        List<Fat32Image.Entry> written = Fat32Image.create(image, root, 0, "MAPLE",
                n -> new ByteArrayInputStream(new byte[(int) n.size]));
        File snap = tmp.newFile("shared.snapshot");

        SharedFolder.writeSnapshot(snap, written);
        Map<String, long[]> back = SharedFolder.readSnapshot(snap);

        assertTrue(back.containsKey("Мій звіт final.txt"));
        assertTrue("nothing changed", SharedFolder.changed(back, written).isEmpty());
    }

    @Test
    public void namesWithLineBreaksSurviveTheRecords() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        file(root, "two\nlines.txt", 4, 5000);
        File image = tmp.newFile("share.img");
        List<Fat32Image.Entry> written = Fat32Image.create(image, root, 0, "MAPLE",
                n -> new ByteArrayInputStream(new byte[(int) n.size]));
        File snap = tmp.newFile("shared.snapshot");
        SharedFolder.writeSnapshot(snap, written);
        assertTrue(SharedFolder.changed(SharedFolder.readSnapshot(snap), written).isEmpty());

        File phone = tmp.newFile("shared.phone");
        SharedFolder.writeOrigin(phone, new SharedFolder.Origin("content://t", true,
                SharedFolder.stamps(root)));
        assertFalse(SharedFolder.changedOnPhone(SharedFolder.readOrigin(phone).files,
                SharedFolder.stamps(root), "two\nlines.txt"));
    }

    @Test
    public void originRemembersFolderAccessAndFiles() throws Exception {
        File f = tmp.newFile("shared.phone");
        SharedFolder.writeOrigin(f, new SharedFolder.Origin("content://docs/tree/a%2Fb", true,
                SharedFolder.stamps(tree())));

        SharedFolder.Origin back = SharedFolder.readOrigin(f);

        assertEquals("content://docs/tree/a%2Fb", back.tree);
        assertTrue(back.writable);
        assertEquals(2, back.files.size());
        assertArrayEquals(new long[]{7, 2000}, back.files.get("docs/b.txt"));
    }

    @Test
    public void imagesOfOlderVersionsHaveNoOrigin() throws Exception {
        assertNull(SharedFolder.readOrigin(new File(tmp.getRoot(), "missing")));
        assertNull(SharedFolder.readOrigin(tmp.newFile("empty")));
    }

    @Test
    public void guestMayOnlyReplacePhoneFilesItHasSeen() {
        Map<String, long[]> then = SharedFolder.stamps(tree());
        assertFalse("untouched on the phone",
                SharedFolder.changedOnPhone(then, SharedFolder.stamps(tree()), "a.txt"));
        assertFalse("same file, other case",
                SharedFolder.changedOnPhone(then, SharedFolder.stamps(tree()), "DOCS/B.TXT"));

        Fat32Image.Node edited = tree();
        edited.children.set(0, new Fat32Image.Node("a.txt", false, 5, 1001, null));
        file(edited, "new.txt", 3, 1);
        Map<String, long[]> now = SharedFolder.stamps(edited);
        assertTrue("edited on the phone", SharedFolder.changedOnPhone(then, now, "a.txt"));
        assertTrue("same new name on both sides",
                SharedFolder.changedOnPhone(then, now, "New.txt"));
        assertFalse("other files", SharedFolder.changedOnPhone(then, now, "docs/b.txt"));

        assertFalse("deleted on the phone: nothing to destroy", SharedFolder.changedOnPhone(then,
                SharedFolder.stamps(Fat32Image.Node.root()), "a.txt"));
    }

    @Test
    public void filesTooLargeForTheDriveCountAsUnseen() {
        Fat32Image.Node onPhone = tree();
        file(onPhone, "disk.iso", Fat32Image.MAX_FILE_SIZE + 1, 1);
        Fat32Image.Node onDrive = tree();
        file(onDrive, "disk.iso", Fat32Image.MAX_FILE_SIZE + 1, 1);
        SharedFolder.dropOversized(onDrive, "", new ArrayList<>());

        assertTrue(SharedFolder.changedOnPhone(SharedFolder.stamps(onDrive),
                SharedFolder.stamps(onPhone), "disk.iso"));
    }

    @Test
    public void conflictNamesKeepTheExtensionAndAreFree() {
        String t = "2026-01-31 14-05";
        assertEquals("report (VM 2026-01-31 14-05).txt",
                SharedFolder.conflictName("report.txt", t, Arrays.asList("report.txt")));
        assertEquals("report (VM 2026-01-31 14-05 2).txt",
                SharedFolder.conflictName("report.txt", t,
                        Arrays.asList("REPORT (vm 2026-01-31 14-05).TXT")));
        assertEquals("Makefile (VM 2026-01-31 14-05)",
                SharedFolder.conflictName("Makefile", t, new ArrayList<>()));
        assertEquals(".profile (VM 2026-01-31 14-05)",
                SharedFolder.conflictName(".profile", t, new ArrayList<>()));
    }
}
