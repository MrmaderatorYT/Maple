package com.ccs.maple.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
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
}
