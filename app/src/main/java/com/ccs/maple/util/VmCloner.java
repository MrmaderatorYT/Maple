package com.ccs.maple.util;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.QemuCommandBuilder;

import org.json.JSONException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.util.UUID;

/** Makes an independent copy of a VM. */
public final class VmCloner {
    private static final String EFIVARS = "efivars.qcow2";
    private static final long HOST_RESERVE = 64L * 1024 * 1024;

    private VmCloner() {
    }

    /**
     * Copies {@code vm} (which must not be running) with its disk. An external disk image is
     * copied into the app, because two VMs must never write to the same one. A suspended VM
     * yields a suspended copy.
     */
    public static VmConfig cloneVm(Context c, VmStore store, VmConfig vm,
                                   VmArchive.Progress progress) throws IOException {
        VmConfig copy;
        try {
            copy = VmConfig.fromJson(vm.toJson());
        } catch (JSONException e) {
            throw new IOException(e);
        }
        copy.id = UUID.randomUUID().toString();
        copy.name = store.uniqueName(vm.name);
        copy.created = System.currentTimeMillis();
        copy.lastUsed = 0;
        File from = store.dir(vm);
        File to = store.dirForCopy(copy.id);
        boolean ok = false;
        try {
            if (!vm.diskUri.isEmpty()) {
                Uri uri = Uri.parse(vm.diskUri);
                copy.diskUri = "";
                copy.diskFile = VmArchive.safeName(QemuCommandBuilder.displayName(c, uri));
                try (ParcelFileDescriptor pfd = openDisk(c, uri);
                     InputStream in = new FileInputStream(pfd.getFileDescriptor())) {
                    long size = pfd.getStatSize();
                    if (size < 0) throw new IOException("the disk image has no known size");
                    requireSpace(to, size);
                    copySparse(in, new File(to, copy.diskFile), size, progress);
                }
            } else if (!vm.diskFile.isEmpty()) {
                File disk = new File(from, vm.diskFile);
                requireSpace(to, DiskInfo.usedBytes(disk));
                try (InputStream in = new FileInputStream(disk)) {
                    copySparse(in, new File(to, copy.diskFile), disk.length(), progress);
                }
            }
            File vars = new File(from, EFIVARS);
            if (vars.isFile()) Io.copyFile(vars, new File(to, EFIVARS));
            store.complete(copy);
            ok = true;
            return copy;
        } finally {
            if (!ok) store.delete(copy.id);
        }
    }

    private static ParcelFileDescriptor openDisk(Context c, Uri uri) throws IOException {
        try {
            ParcelFileDescriptor pfd = c.getContentResolver().openFileDescriptor(uri, "r");
            if (pfd != null) return pfd;
        } catch (Exception e) {
            throw new IOException("cannot open the disk image: " + e.getMessage());
        }
        throw new IOException("cannot open the disk image");
    }

    private static void requireSpace(File dir, long bytes) throws IOException {
        if (bytes + HOST_RESERVE > dir.getUsableSpace()) {
            throw new IOException("not enough free storage: " + Io.humanSize(bytes) + " needed");
        }
    }

    /**
     * Copies a disk image without writing blocks that are all zero, so that a mostly empty raw
     * image does not grow to its full size. {@code size} is only used for the progress.
     */
    static void copySparse(InputStream in, File target, long size, VmArchive.Progress progress)
            throws IOException {
        byte[] buf = new byte[1 << 16];
        long pos = 0;
        try (RandomAccessFile out = new RandomAccessFile(target, "rw")) {
            while (true) {
                if (progress != null && progress.cancelled()) {
                    throw new InterruptedIOException("cancelled");
                }
                int n = 0;
                int r;
                while (n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0) n += r;
                if (n == 0) break;
                if (!allZero(buf, n)) {
                    out.seek(pos);
                    out.write(buf, 0, n);
                }
                pos += n;
                if (progress != null && (pos >> 16) % 16 == 0) progress.onProgress(pos, size);
            }
            out.setLength(pos);
            out.getFD().sync();
        }
        if (progress != null) progress.onProgress(pos, size);
    }

    private static boolean allZero(byte[] buf, int n) {
        for (int i = 0; i < n; i++) {
            if (buf[i] != 0) return false;
        }
        return true;
    }
}
