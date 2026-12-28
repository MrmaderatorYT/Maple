package com.ccs.maple.util;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.QemuCommandBuilder;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipException;

/**
 * A whole VM in one file, for backups and for moving a VM to another phone.
 *
 * <p>The file is a gzip-compressed tar archive (it opens with ordinary archive tools):
 * {@code maple-vm.json} with the settings, {@code disk/<name>} with the disk image, and
 * {@code efivars.qcow2} for UEFI machines. An external disk image is copied into the archive,
 * so the result does not depend on files elsewhere on the phone. Installer images and the
 * shared folder are not included.
 */
public final class VmArchive {
    public static final String EXTENSION = "maplevm";

    private static final String MANIFEST = "maple-vm.json";
    private static final String DISK_DIR = "disk/";
    private static final String EFIVARS = "efivars.qcow2";
    private static final int FORMAT = 1;
    private static final int BLOCK = 512;
    private static final long HOST_RESERVE = 64L * 1024 * 1024;

    public interface Progress {
        /** {@code total} is -1 when it is not known. */
        void onProgress(long done, long total);

        boolean cancelled();
    }

    /** Why an archive cannot be imported, with a text for the user. */
    static final class BadArchiveException extends IOException {
        final int text;

        BadArchiveException(int text, String message) {
            super(message);
            this.text = text;
        }
    }

    private VmArchive() {
    }

    // ------------------------------------------------------------------ export

    /** Writes {@code vm} (which must not be running) to {@code rawOut}. */
    public static void exportVm(Context c, VmStore store, VmConfig vm, OutputStream rawOut,
                                Progress progress) throws IOException {
        File vmDir = store.dir(vm);
        VmConfig copy;
        try {
            copy = VmConfig.fromJson(vm.toJson());
        } catch (JSONException e) {
            throw new IOException(e);
        }

        File diskFile = null;
        ParcelFileDescriptor diskFd = null;
        long diskSize = 0;
        String diskName = "";
        try {
            if (!vm.diskUri.isEmpty()) {
                Uri uri = Uri.parse(vm.diskUri);
                try {
                    diskFd = c.getContentResolver().openFileDescriptor(uri, "r");
                } catch (Exception e) {
                    throw new IOException("cannot open the disk image: " + e.getMessage());
                }
                if (diskFd == null) throw new IOException("cannot open the disk image");
                diskSize = diskFd.getStatSize();
                if (diskSize < 0) throw new IOException("the disk image has no known size");
                diskName = safeName(QemuCommandBuilder.displayName(c, uri));
            } else if (!vm.diskFile.isEmpty()) {
                diskFile = new File(vmDir, vm.diskFile);
                if (!diskFile.isFile()) throw new IOException("disk image missing");
                diskSize = diskFile.length();
                diskName = vm.diskFile;
            }
            File vars = new File(vmDir, EFIVARS);
            boolean hadMedia = vm.hasCd() || !vm.sharedUri.isEmpty();

            copy.diskUri = "";
            copy.diskFile = diskName;
            copy.cdUri = "";
            copy.cdPath = "";
            copy.cdLabel = "";
            copy.cdIsDiskImage = false;
            copy.bootCdFirst = false;
            copy.sharedUri = "";
            copy.bootSnapshot = "";
            // A saved state only resumes on identical virtual hardware.
            if (hadMedia) copy.hasSuspendState = false;

            byte[] manifest;
            try {
                JSONObject m = new JSONObject();
                m.put("format", FORMAT);
                m.put("app", "maple");
                m.put("config", copy.toJson());
                manifest = m.toString(2).getBytes(StandardCharsets.UTF_8);
            } catch (JSONException e) {
                throw new IOException(e);
            }

            long total = manifest.length + diskSize + (vars.isFile() ? vars.length() : 0);
            long[] done = {0};
            try (OutputStream out = new FastGzip(rawOut)) {
                writeEntry(out, MANIFEST, manifest.length,
                        new java.io.ByteArrayInputStream(manifest), done, total, progress);
                if (!diskName.isEmpty()) {
                    try (InputStream in = diskFd != null
                            ? new FileInputStream(diskFd.getFileDescriptor())
                            : new FileInputStream(diskFile)) {
                        writeEntry(out, DISK_DIR + diskName, diskSize, in, done, total, progress);
                    }
                }
                if (vars.isFile()) {
                    try (InputStream in = new FileInputStream(vars)) {
                        writeEntry(out, EFIVARS, vars.length(), in, done, total, progress);
                    }
                }
                out.write(new byte[2 * BLOCK]); // end-of-archive marker
            }
        } finally {
            if (diskFd != null) {
                try {
                    diskFd.close();
                } catch (IOException ignored) {
                    // nothing to do
                }
            }
        }
    }

    /** gzip at the fastest level: disk images are large and phones are slow. */
    private static final class FastGzip extends GZIPOutputStream {
        FastGzip(OutputStream out) throws IOException {
            super(out, 1 << 16);
            def.setLevel(Deflater.BEST_SPEED);
        }
    }

    /** A file name suggestion for the archive of a VM called {@code vmName}. */
    public static String safeTitle(String vmName) {
        String s = vmName == null ? "" : vmName.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        return s.isEmpty() ? "vm" : s;
    }

    /** Keeps the extension (QEMU picks the disk format from it) and drops odd characters. */
    static String safeName(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; name != null && i < name.length() && sb.length() < 80; i++) {
            char ch = name.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '-';
            sb.append(ok ? ch : '_');
        }
        String s = sb.toString();
        while (s.startsWith(".")) s = s.substring(1);
        return s.isEmpty() ? "disk.img" : s;
    }

    // ------------------------------------------------------------------ import

    /**
     * Reads an archive and stores it as a new VM. {@code compressedSize} is the size of the
     * archive file when known (for progress), else -1.
     */
    public static VmConfig importVm(Context c, VmStore store, InputStream rawIn,
                                    long compressedSize, Progress progress) throws IOException {
        try {
            return read(c, store, rawIn, compressedSize, progress);
        } catch (IOException e) {
            int text = explain(e);
            if (text == 0) throw e;
            throw new IOException(c.getString(text), e);
        }
    }

    /** The text that explains to the user why the import failed, or 0 if there is none. */
    static int explain(IOException e) {
        if (e instanceof BadArchiveException) return ((BadArchiveException) e).text;
        // The file ends too early, or its contents do not unpack.
        if (e instanceof EOFException || e instanceof ZipException) {
            return R.string.archive_damaged;
        }
        return 0;
    }

    /** Starts unpacking; anything that is not gzip was not made by {@link #exportVm}. */
    static InputStream unzip(InputStream in) throws IOException {
        try {
            return new GZIPInputStream(in, 1 << 16);
        } catch (EOFException | ZipException e) {
            throw notMaple();
        }
    }

    private static BadArchiveException notMaple() {
        return new BadArchiveException(R.string.archive_not_maple, "not a Maple VM archive");
    }

    private static BadArchiveException damaged(String message) {
        return new BadArchiveException(R.string.archive_damaged, message);
    }

    private static VmConfig read(Context c, VmStore store, InputStream rawIn,
                                 long compressedSize, Progress progress) throws IOException {
        CountingInputStream counter = new CountingInputStream(rawIn);
        String id = UUID.randomUUID().toString();
        File vmDir = null;
        boolean ok = false;
        try (InputStream in = unzip(counter)) {
            VmConfig vm = null;
            byte[] header = new byte[BLOCK];
            while (readHeader(in, header)) {
                String name = entryName(header);
                long size = entrySize(header);
                int type = header[156] & 0xFF;
                boolean regular = type == '0' || type == 0;
                if (vm == null) {
                    if (!regular || !MANIFEST.equals(name) || size > (1 << 20)) {
                        throw notMaple();
                    }
                    byte[] json = new byte[(int) size];
                    readFully(in, json, json.length);
                    skipPadding(in, size);
                    vm = parseManifest(json);
                    vm.id = id;
                    vmDir = store.dirForCopy(id);
                    continue;
                }
                File target = null;
                if (regular && name.equals(DISK_DIR + vm.diskFile) && !vm.diskFile.isEmpty()) {
                    target = new File(vmDir, vm.diskFile);
                } else if (regular && name.equals(EFIVARS)) {
                    target = new File(vmDir, EFIVARS);
                }
                if (target == null) {
                    skip(in, size);
                } else {
                    long available = new StatFs(vmDir.getAbsolutePath()).getAvailableBytes();
                    if (size + HOST_RESERVE > available) {
                        throw new IOException(c.getString(R.string.archive_no_space,
                                Sizes.format(c, size)));
                    }
                    try (OutputStream out = new FileOutputStream(target)) {
                        copy(in, out, size, () -> {
                            if (progress != null) {
                                progress.onProgress(counter.count, compressedSize);
                            }
                        }, progress);
                    }
                }
                skipPadding(in, size);
            }
            if (vm == null) throw notMaple();
            if (!vm.diskFile.isEmpty() && !new File(vmDir, vm.diskFile).isFile()) {
                throw damaged("the archive has no disk image");
            }
            vm.name = store.uniqueName(vm.name);
            vm.created = System.currentTimeMillis();
            vm.lastUsed = 0;
            store.complete(vm);
            ok = true;
            return vm;
        } finally {
            if (!ok && vmDir != null) store.delete(id);
        }
    }

    static VmConfig parseManifest(byte[] json) throws IOException {
        try {
            JSONObject m = new JSONObject(new String(json, StandardCharsets.UTF_8));
            if (!"maple".equals(m.optString("app")) || m.optJSONObject("config") == null) {
                throw notMaple();
            }
            if (m.optInt("format", 0) > FORMAT) {
                throw new BadArchiveException(R.string.archive_newer,
                        "this archive was made by a newer version of Maple");
            }
            VmConfig vm = VmConfig.fromJson(m.getJSONObject("config"));
            // Nothing in an archive may point outside the new VM's own directory.
            if (!vm.diskFile.isEmpty() && !Fat32Image.validName(vm.diskFile)) {
                throw damaged("bad disk name in the archive");
            }
            vm.diskUri = "";
            vm.cdUri = "";
            vm.cdPath = "";
            vm.cdLabel = "";
            vm.bootCdFirst = false;
            vm.sharedUri = "";
            vm.bootSnapshot = "";
            return vm;
        } catch (JSONException e) {
            throw notMaple();
        }
    }

    // ------------------------------------------------------------------ tar

    static void writeEntry(OutputStream out, String name, long size, InputStream data,
                           long[] done, long total, Progress progress) throws IOException {
        out.write(tarHeader(name, size));
        copy(data, out, size, () -> {
            if (progress != null) progress.onProgress(done[0], total);
        }, progress, done);
        int pad = (int) ((BLOCK - size % BLOCK) % BLOCK);
        if (pad > 0) out.write(new byte[pad]);
    }

    static byte[] tarHeader(String name, long size) throws IOException {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        if (nameBytes.length > 100) throw new IOException("name too long: " + name);
        byte[] h = new byte[BLOCK];
        System.arraycopy(nameBytes, 0, h, 0, nameBytes.length);
        octal(h, 100, 8, 0644);
        octal(h, 108, 8, 0);
        octal(h, 116, 8, 0);
        if (size < 0x200000000L) {
            octal(h, 124, 12, size);
        } else {
            // GNU extension for files of 8 GiB and more: the size as a binary number.
            h[124] = (byte) 0x80;
            for (int i = 0; i < 8; i++) h[135 - i] = (byte) (size >>> (8 * i));
        }
        octal(h, 136, 12, System.currentTimeMillis() / 1000);
        h[156] = '0';
        System.arraycopy("ustar\u000000".getBytes(StandardCharsets.US_ASCII), 0, h, 257, 8);
        java.util.Arrays.fill(h, 148, 156, (byte) ' ');
        int sum = 0;
        for (byte b : h) sum += b & 0xFF;
        byte[] cs = String.format("%06o", sum).getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(cs, 0, h, 148, 6);
        h[154] = 0;
        h[155] = ' ';
        return h;
    }

    private static void octal(byte[] h, int off, int len, long value) {
        String s = Long.toOctalString(value);
        int digits = len - 1;
        for (int i = 0; i < digits; i++) {
            int idx = s.length() - digits + i;
            h[off + i] = (byte) (idx >= 0 ? s.charAt(idx) : '0');
        }
        h[off + digits] = 0;
    }

    /** Reads the next header; false at the end of the archive. */
    static boolean readHeader(InputStream in, byte[] header) throws IOException {
        int n = 0;
        while (n < BLOCK) {
            int r = in.read(header, n, BLOCK - n);
            if (r < 0) {
                if (n == 0) return false;
                throw new EOFException("truncated archive");
            }
            n += r;
        }
        for (byte b : header) {
            if (b != 0) return true;
        }
        return false;
    }

    static String entryName(byte[] h) {
        int end = 0;
        while (end < 100 && h[end] != 0) end++;
        return new String(h, 0, end, StandardCharsets.UTF_8);
    }

    static long entrySize(byte[] h) throws IOException {
        if ((h[124] & 0x80) != 0) {
            long v = 0;
            for (int i = 128; i < 136; i++) v = (v << 8) | (h[i] & 0xFF);
            if (v < 0) throw damaged("bad archive entry size");
            return v;
        }
        long v = 0;
        for (int i = 124; i < 136; i++) {
            int b = h[i] & 0xFF;
            if (b == 0 || b == ' ') {
                if (v == 0) continue;
                break;
            }
            if (b < '0' || b > '7') throw damaged("bad archive entry size");
            v = (v << 3) | (b - '0');
        }
        return v;
    }

    private static void readFully(InputStream in, byte[] buf, int len) throws IOException {
        int n = 0;
        while (n < len) {
            int r = in.read(buf, n, len - n);
            if (r < 0) throw new EOFException("truncated archive");
            n += r;
        }
    }

    private static void skip(InputStream in, long count) throws IOException {
        byte[] buf = new byte[1 << 16];
        while (count > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, count));
            if (r < 0) throw new EOFException("truncated archive");
            count -= r;
        }
    }

    private static void skipPadding(InputStream in, long size) throws IOException {
        skip(in, (BLOCK - size % BLOCK) % BLOCK);
    }

    private static void copy(InputStream in, OutputStream out, long size, Runnable tick,
                             Progress progress) throws IOException {
        copy(in, out, size, tick, progress, null);
    }

    private static void copy(InputStream in, OutputStream out, long size, Runnable tick,
                             Progress progress, long[] done) throws IOException {
        byte[] buf = new byte[1 << 16];
        long left = size;
        long sinceTick = 0;
        while (left > 0) {
            if (progress != null && progress.cancelled()) {
                throw new InterruptedIOException("cancelled");
            }
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) throw new EOFException("unexpected end of data");
            out.write(buf, 0, r);
            left -= r;
            if (done != null) done[0] += r;
            sinceTick += r;
            if (sinceTick >= (1 << 20)) {
                sinceTick = 0;
                tick.run();
            }
        }
        tick.run();
    }

    private static final class CountingInputStream extends java.io.FilterInputStream {
        volatile long count;

        CountingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }
    }
}
