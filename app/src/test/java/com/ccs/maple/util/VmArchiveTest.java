package com.ccs.maple.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.GZIPOutputStream;

public class VmArchiveTest {

    private static byte[] manifest(VmConfig vm, int format) throws Exception {
        JSONObject m = new JSONObject();
        m.put("format", format);
        m.put("app", "maple");
        m.put("config", vm.toJson());
        return m.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void entriesRoundTripThroughTheTarStream() throws Exception {
        byte[] small = "{\"hello\":1}".getBytes(StandardCharsets.UTF_8);
        byte[] disk = new byte[70_000]; // not a multiple of the 512-byte block
        new Random(7).nextBytes(disk);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long[] done = {0};
        VmArchive.writeEntry(out, "maple-vm.json", small.length, new ByteArrayInputStream(small),
                done, small.length + disk.length, null);
        VmArchive.writeEntry(out, "disk/disk.qcow2", disk.length, new ByteArrayInputStream(disk),
                done, small.length + disk.length, null);
        out.write(new byte[1024]);
        assertEquals(small.length + disk.length, done[0]);
        assertEquals("tar is made of 512-byte blocks", 0, out.size() % 512);

        InputStream in = new ByteArrayInputStream(out.toByteArray());
        byte[] header = new byte[512];
        assertTrue(VmArchive.readHeader(in, header));
        assertEquals("maple-vm.json", VmArchive.entryName(header));
        assertEquals(small.length, VmArchive.entrySize(header));
        byte[] gotSmall = new byte[small.length];
        assertEquals(small.length, in.read(gotSmall));
        assertArrayEquals(small, gotSmall);
        assertEquals(512 - small.length, in.skip(512 - small.length));

        assertTrue(VmArchive.readHeader(in, header));
        assertEquals("disk/disk.qcow2", VmArchive.entryName(header));
        assertEquals(disk.length, VmArchive.entrySize(header));
        byte[] gotDisk = new byte[disk.length];
        int n = 0;
        while (n < gotDisk.length) n += in.read(gotDisk, n, gotDisk.length - n);
        assertArrayEquals(disk, gotDisk);
        long pad = (512 - disk.length % 512) % 512;
        assertEquals(pad, in.skip(pad));

        assertFalse("end-of-archive marker", VmArchive.readHeader(in, header));
    }

    @Test
    public void sizesOf8GibAndMoreSurviveTheHeader() throws Exception {
        long justUnder = 0x200000000L - 1;       // largest size the octal field holds
        long huge = 300L * 1024 * 1024 * 1024;   // a 300 GB disk image
        assertEquals(justUnder, VmArchive.entrySize(VmArchive.tarHeader("a", justUnder)));
        assertEquals(0x200000000L, VmArchive.entrySize(VmArchive.tarHeader("a", 0x200000000L)));
        assertEquals(huge, VmArchive.entrySize(VmArchive.tarHeader("disk/big.qcow2", huge)));
        assertEquals(0, VmArchive.entrySize(VmArchive.tarHeader("empty", 0)));
    }

    @Test
    public void headerChecksumIsValid() throws Exception {
        byte[] h = VmArchive.tarHeader("disk/disk.qcow2", 12345);
        int stored = Integer.parseInt(new String(h, 148, 6, StandardCharsets.US_ASCII), 8);
        int sum = 0;
        for (int i = 0; i < 512; i++) sum += (i >= 148 && i < 156) ? ' ' : (h[i] & 0xFF);
        assertEquals(sum, stored);
        assertEquals("ustar", new String(h, 257, 5, StandardCharsets.US_ASCII));
    }

    @Test
    public void manifestDropsEverythingThatPointsOutsideTheVm() throws Exception {
        VmConfig vm = new VmConfig();
        vm.name = "Debian";
        vm.diskFile = "disk.qcow2";
        vm.diskUri = "content://elsewhere/disk";
        vm.cdUri = "content://elsewhere/cd.iso";
        vm.cdPath = "/data/other/app/file.iso";
        vm.sharedUri = "content://tree/Documents";
        vm.bootCdFirst = true;
        vm.ramMb = 2048;

        VmConfig back = VmArchive.parseManifest(manifest(vm, 1));

        assertEquals("Debian", back.name);
        assertEquals(2048, back.ramMb);
        assertEquals("disk.qcow2", back.diskFile);
        assertEquals("", back.diskUri);
        assertEquals("", back.cdUri);
        assertEquals("", back.cdPath);
        assertEquals("", back.sharedUri);
        assertFalse(back.bootCdFirst);
    }

    @Test
    public void manifestWithPathInDiskNameIsRejected() throws Exception {
        for (String bad : new String[]{"../../other/config.json", "a/b.qcow2", ".."}) {
            VmConfig vm = new VmConfig();
            vm.diskFile = bad;
            try {
                VmArchive.parseManifest(manifest(vm, 1));
                fail("accepted disk name " + bad);
            } catch (IOException expected) {
                // good
            }
        }
    }

    @Test
    public void archivesFromNewerVersionsAndForeignFilesAreRefused() throws Exception {
        try {
            VmArchive.parseManifest(manifest(new VmConfig(), 99));
            fail("accepted a newer format");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("newer"));
        }
        try {
            VmArchive.parseManifest("{\"app\":\"other\"}".getBytes(StandardCharsets.UTF_8));
            fail("accepted a foreign file");
        } catch (IOException expected) {
            // good
        }
        try {
            VmArchive.parseManifest("not json at all".getBytes(StandardCharsets.UTF_8));
            fail("accepted garbage");
        } catch (IOException expected) {
            // good
        }
    }

    /** Unpacks everything and returns the text the user would see, or 0 if nothing is wrong. */
    private static int explained(byte[] file) {
        try (InputStream in = VmArchive.unzip(new ByteArrayInputStream(file))) {
            byte[] buf = new byte[4096];
            while (in.read(buf) >= 0) {
                // only looking for errors
            }
            return 0;
        } catch (IOException e) {
            return VmArchive.explain(e);
        }
    }

    @Test
    public void damagedAndForeignFilesAreExplainedToTheUser() throws Exception {
        byte[] data = new byte[200_000];
        new Random(3).nextBytes(data);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(data);
        }
        byte[] good = out.toByteArray();
        assertEquals(0, explained(good));
        assertEquals("cut short", R.string.archive_damaged,
                explained(Arrays.copyOf(good, good.length / 2)));
        byte[] flipped = good.clone();
        flipped[good.length / 2] ^= 0x55;
        assertEquals("changed", R.string.archive_damaged, explained(flipped));
        assertEquals("not gzip", R.string.archive_not_maple, explained(data));
        assertEquals("empty", R.string.archive_not_maple, explained(new byte[0]));
        assertEquals("other errors keep their own text", 0,
                VmArchive.explain(new IOException("disk full")));
        try {
            VmArchive.parseManifest(manifest(new VmConfig(), 99));
            fail("accepted a newer format");
        } catch (IOException e) {
            assertEquals(R.string.archive_newer, VmArchive.explain(e));
        }
    }

    @Test
    public void diskNameKeepsItsExtension() {
        assertEquals("Windows_10__copy_.vhdx", VmArchive.safeName("Windows 10 (copy).vhdx"));
        assertEquals("disk.img", VmArchive.safeName(""));
        assertEquals("disk.img", VmArchive.safeName(null));
        assertEquals("hidden.qcow2", VmArchive.safeName("..hidden.qcow2"));
        assertEquals("My VM", VmArchive.safeTitle("My VM"));
        assertEquals("a_b_c", VmArchive.safeTitle("a/b:c"));
        assertEquals("vm", VmArchive.safeTitle("  "));
    }
}
