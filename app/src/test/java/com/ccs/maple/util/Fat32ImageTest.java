package com.ccs.maple.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

public class Fat32ImageTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private final Map<Fat32Image.Node, byte[]> data = new HashMap<>();

    private Fat32Image.Node file(Fat32Image.Node parent, String name, byte[] content) {
        Fat32Image.Node n = new Fat32Image.Node(name, false, content.length,
                1_700_000_000_000L, null);
        parent.children.add(n);
        data.put(n, content);
        return n;
    }

    private static Fat32Image.Node dir(Fat32Image.Node parent, String name) {
        Fat32Image.Node n = new Fat32Image.Node(name, true, 0, 1_700_000_000_000L, null);
        parent.children.add(n);
        return n;
    }

    private static byte[] random(int size, long seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    private File build(Fat32Image.Node root, long free) throws IOException {
        File image = tmp.newFile("share.img");
        Fat32Image.create(image, root, free, "MAPLE", n -> new ByteArrayInputStream(data.get(n)));
        return image;
    }

    private static Map<String, Fat32Image.Entry> index(List<Fat32Image.Entry> list) {
        Map<String, Fat32Image.Entry> m = new HashMap<>();
        for (Fat32Image.Entry e : list) m.put(e.path, e);
        return m;
    }

    private static byte[] read(Fat32Image.Reader r, Fat32Image.Entry e) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        r.copy(e, out);
        return out.toByteArray();
    }

    @Test
    public void everyFileReadsBackWithItsNameAndContents() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        file(root, "README.TXT", "plain 8.3 name".getBytes("UTF-8"));
        file(root, "readme.md", "lower case".getBytes("UTF-8"));
        file(root, "empty.bin", new byte[0]);
        file(root, "exactly one cluster.bin", random(4096, 1));
        Fat32Image.Node docs = dir(root, "Документи");
        file(docs, "Лист до друга.txt", "привіт".getBytes("UTF-8"));
        Fat32Image.Node deep = dir(dir(docs, "Звіти 2026"), "ще глибше");
        byte[] big = random(300_000, 2);
        file(deep, "Дуже довга назва файлу з пробілами та крапками.v2.final.tar.gz", big);

        try (Fat32Image.Reader r = new Fat32Image.Reader(build(root, 0))) {
            Map<String, Fat32Image.Entry> found = index(r.list());
            assertEquals(9, found.size());
            assertTrue(found.get("Документи").dir);
            assertTrue(found.get("Документи/Звіти 2026/ще глибше").dir);
            assertEquals("plain 8.3 name", new String(read(r, found.get("README.TXT")), "UTF-8"));
            assertEquals("lower case", new String(read(r, found.get("readme.md")), "UTF-8"));
            assertEquals(0, found.get("empty.bin").size);
            assertEquals(4096, found.get("exactly one cluster.bin").size);
            assertEquals("привіт", new String(
                    read(r, found.get("Документи/Лист до друга.txt")), "UTF-8"));
            assertArrayEquals(big, read(r, found.get("Документи/Звіти 2026/ще глибше/"
                    + "Дуже довга назва файлу з пробілами та крапками.v2.final.tar.gz")));
        }
    }

    @Test
    public void directoryLargerThanOneClusterKeepsAllEntries() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        Fat32Image.Node many = dir(root, "many");
        // Each long name takes several directory slots; 400 of them span many clusters.
        for (int i = 0; i < 400; i++) {
            file(many, "Файл номер " + i + ".txt", ("file " + i).getBytes("UTF-8"));
        }
        try (Fat32Image.Reader r = new Fat32Image.Reader(build(root, 0))) {
            Map<String, Fat32Image.Entry> found = index(r.list());
            assertEquals(401, found.size());
            for (int i = 0; i < 400; i += 37) {
                assertEquals("file " + i, new String(
                        read(r, found.get("many/Файл номер " + i + ".txt")), "UTF-8"));
            }
        }
    }

    @Test
    public void namesThatShortenToTheSameAliasStayDistinct() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        for (int i = 0; i < 25; i++) {
            file(root, "long file name number " + i + ".text", new byte[]{(byte) i});
        }
        try (Fat32Image.Reader r = new Fat32Image.Reader(build(root, 0))) {
            Map<String, Fat32Image.Entry> found = index(r.list());
            assertEquals(25, found.size());
            for (int i = 0; i < 25; i++) {
                assertArrayEquals(new byte[]{(byte) i},
                        read(r, found.get("long file name number " + i + ".text")));
            }
        }
    }

    @Test
    public void imageHasValidBootSectorsAndPartitionTable() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        file(root, "A.TXT", new byte[]{1, 2, 3});
        File image = build(root, 10 * 1024 * 1024);
        try (RandomAccessFile raf = new RandomAccessFile(image, "r")) {
            byte[] mbr = new byte[512];
            raf.readFully(mbr);
            assertEquals(0x55, mbr[510] & 0xFF);
            assertEquals(0xAA, mbr[511] & 0xFF);
            assertEquals("FAT32 with LBA", 0x0C, mbr[446 + 4]);
            long start = (mbr[454] & 0xFF) | ((mbr[455] & 0xFF) << 8) | ((mbr[456] & 0xFF) << 16);
            long sectors = (mbr[458] & 0xFFL) | ((mbr[459] & 0xFFL) << 8)
                    | ((mbr[460] & 0xFFL) << 16) | ((mbr[461] & 0xFFL) << 24);
            assertEquals("partition fills the image", image.length(), (start + sectors) * 512);

            byte[] boot = new byte[512];
            byte[] backup = new byte[512];
            raf.seek(start * 512);
            raf.readFully(boot);
            raf.seek((start + 6) * 512);
            raf.readFully(backup);
            assertArrayEquals("backup boot sector matches", boot, backup);
            assertEquals("FAT32   ", new String(boot, 82, 8, "US-ASCII"));
            // Fewer clusters than this and drivers would treat the volume as FAT16.
            int spc = boot[13] & 0xFF;
            long fatSize = (boot[36] & 0xFFL) | ((boot[37] & 0xFFL) << 8)
                    | ((boot[38] & 0xFFL) << 16);
            long clusters = (sectors - 32 - 2 * fatSize) / spc;
            assertTrue("cluster count " + clusters, clusters >= 65525);
        }
    }

    @Test
    public void fileThatShrankSinceListingIsStoredAtItsRealSize() throws Exception {
        Fat32Image.Node root = Fat32Image.Node.root();
        Fat32Image.Node shrunk = new Fat32Image.Node("log.txt", false, 9000, 0, null);
        root.children.add(shrunk);
        data.put(shrunk, "only this".getBytes("UTF-8")); // listed as 9000 bytes
        file(root, "after.bin", random(5000, 3));
        try (Fat32Image.Reader r = new Fat32Image.Reader(build(root, 0))) {
            Map<String, Fat32Image.Entry> found = index(r.list());
            assertEquals(9, found.get("log.txt").size);
            assertEquals("only this", new String(read(r, found.get("log.txt")), "UTF-8"));
            assertArrayEquals(random(5000, 3), read(r, found.get("after.bin")));
        }
    }

    @Test
    public void readerRefusesSomethingThatIsNotFat32() throws Exception {
        File junk = tmp.newFile("junk.img");
        try (RandomAccessFile raf = new RandomAccessFile(junk, "rw")) {
            raf.setLength(4 * 1024 * 1024);
        }
        try {
            new Fat32Image.Reader(junk).close();
            fail("expected an error");
        } catch (IOException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    @Test
    public void validNameRejectsPathTricks() {
        assertTrue(Fat32Image.validName("notes.txt"));
        assertTrue(Fat32Image.validName(".hidden"));
        assertFalse(Fat32Image.validName(".."));
        assertFalse(Fat32Image.validName("."));
        assertFalse(Fat32Image.validName("a/b"));
        assertFalse(Fat32Image.validName("a\\b"));
        assertFalse(Fat32Image.validName(""));
        assertFalse(Fat32Image.validName(null));
    }
}
