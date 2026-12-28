package com.ccs.maple.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Random;

public class DiskToolsTest {
    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private File file(String name, byte[] data) throws IOException {
        File f = tmp.newFile(name);
        Files.write(f.toPath(), data);
        return f;
    }

    @Test
    public void virtualSizeOfQcow2ComesFromItsHeader() throws Exception {
        byte[] h = new byte[512];
        ByteBuffer.wrap(h).putInt(0x514649fb).putInt(3).putLong(0).putInt(0).putInt(16)
                .putLong(16L << 30);
        // The name does not matter: an imported image may have a misleading one.
        assertEquals(16L << 30, DiskInfo.virtualSize(file("disk.qcow2", h)));
        assertEquals(16L << 30, DiskInfo.virtualSize(file("disk.img", h)));
    }

    @Test
    public void virtualSizeOfRawImageIsItsLength() throws Exception {
        assertEquals(4096, DiskInfo.virtualSize(file("a.img", new byte[4096])));
        assertEquals(3, DiskInfo.virtualSize(file("b.raw", new byte[3])));
    }

    @Test
    public void virtualSizeIsUnknownForOtherFormatsAndMissingFiles() throws Exception {
        assertEquals(-1, DiskInfo.virtualSize(file("a.vmdk", new byte[4096])));
        assertEquals(-1, DiskInfo.virtualSize(new File(tmp.getRoot(), "none.img")));
    }

    @Test
    public void sparseCopyIsIdentical() throws Exception {
        byte[] data = new byte[(1 << 20) + 12345];
        new Random(1).nextBytes(data);
        java.util.Arrays.fill(data, 65536, 65536 * 9, (byte) 0);          // a hole in the middle
        java.util.Arrays.fill(data, 65536 * 14, data.length, (byte) 0);   // and one at the end
        File out = new File(tmp.getRoot(), "copy");
        VmCloner.copySparse(new ByteArrayInputStream(data), out, data.length, null);
        assertArrayEquals(data, Files.readAllBytes(out.toPath()));
    }

    @Test
    public void sparseCopyOfNothing() throws Exception {
        File out = new File(tmp.getRoot(), "copy");
        VmCloner.copySparse(new ByteArrayInputStream(new byte[0]), out, 0, null);
        assertTrue(out.isFile());
        assertEquals(0, out.length());
    }

    @Test
    public void sparseCopyCanBeCancelled() {
        assertThrows(IOException.class, () -> VmCloner.copySparse(
                new ByteArrayInputStream(new byte[100]), new File(tmp.getRoot(), "copy"), 100,
                new VmArchive.Progress() {
                    @Override
                    public void onProgress(long done, long total) {
                    }

                    @Override
                    public boolean cancelled() {
                        return true;
                    }
                }));
    }

    @Test
    public void sizesAreShort() {
        assertEquals("1.5", Sizes.number(1.5, Locale.US));
        assertEquals("1,5", Sizes.number(1.5, new Locale("uk")));
        assertEquals("2", Sizes.number(2.0, Locale.US));
        assertEquals("2", Sizes.number(1.96, Locale.US));
        assertEquals("353", Sizes.number(353.4, Locale.US));
    }

    @Test
    public void safeMemoryLeavesRoomForAndroid() {
        assertEquals(2176, HostMemory.safeGuestMb(3647L << 20));
        assertEquals(4864, HostMemory.safeGuestMb(8192L << 20));
        assertEquals(128, HostMemory.safeGuestMb(64L << 20));
    }
}
