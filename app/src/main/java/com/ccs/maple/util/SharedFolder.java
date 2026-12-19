package com.ccs.maple.util;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A folder shared between the phone and a VM, without broad storage access.
 *
 * <p>The user picks a folder with the system folder picker (a document tree). Before the VM
 * starts, the folder is written into a FAT32 disk image in the VM's private directory, and the
 * guest gets that image as a USB stick. When the share is writable, files the guest created or
 * changed are copied back into the picked folder after the VM shuts down. Files deleted in the
 * guest are not deleted on the phone.
 *
 * <p>The image is reused as long as the folder on the phone has not changed, so a large share
 * is only copied once.
 */
public final class SharedFolder {
    private static final String TAG = "MapleShare";

    private static final String IMAGE = "shared.img";
    private static final String SNAPSHOT = "shared.snapshot";
    private static final String SOURCE = "shared.source";
    private static final int FORMAT = 2;

    private static final long MIB = 1024L * 1024;
    /** Room kept free on the phone after the image has been written. */
    private static final long HOST_RESERVE = 64 * MIB;

    private SharedFolder() {
    }

    /** The disk image the guest sees as a USB stick. */
    public static File image(File vmDir) {
        return new File(vmDir, IMAGE);
    }

    /** Thrown when the phone has too little free storage for the image. */
    public static final class NoSpaceException extends IOException {
        public final long needed;

        public NoSpaceException(long needed) {
            super("not enough free storage for the shared folder");
            this.needed = needed;
        }
    }

    /** What {@link #prepare} did. */
    public static final class Prepared {
        /** False when the existing image was still up to date. */
        public boolean rebuilt;
        /** Files left out because FAT32 cannot hold them (4 GB or larger). */
        public final List<String> skipped = new ArrayList<>();
    }

    // ------------------------------------------------------------------ phone -> VM

    /** Makes sure the image reflects the picked folder. */
    public static Prepared prepare(Context c, Uri tree, File vmDir, boolean writable)
            throws IOException {
        ContentResolver cr = c.getContentResolver();
        Fat32Image.Node root = Fat32Image.Node.root();
        listTree(cr, tree, DocumentsContract.getTreeDocumentId(tree), root);

        Prepared result = new Prepared();
        String signature = signature(root, writable);
        File image = image(vmDir);
        File source = new File(vmDir, SOURCE);
        if (image.isFile() && source.isFile() && signature.equals(Io.readText(source).trim())) {
            return result;
        }

        dropOversized(root, "", result.skipped);
        long content = totalSize(root);
        //noinspection ResultOfMethodCallIgnored
        image.delete();
        //noinspection ResultOfMethodCallIgnored
        source.delete();
        long available = new StatFs(vmDir.getAbsolutePath()).getAvailableBytes();
        if (content + HOST_RESERVE > available) throw new NoSpaceException(content + HOST_RESERVE);
        long free = 0;
        if (writable) {
            // Room for the guest to write into. The image is sparse, so this costs nothing
            // until it is used, but it must not let the guest fill the phone.
            free = Math.max(128 * MIB, Math.min(content / 4, 4096 * MIB));
            free = Math.max(16 * MIB, Math.min(free, available - content - HOST_RESERVE));
        }

        File tmp = new File(vmDir, IMAGE + ".tmp");
        List<Fat32Image.Entry> written;
        try {
            written = Fat32Image.create(tmp, root, free, "MAPLE", file -> cr.openInputStream(
                    DocumentsContract.buildDocumentUriUsingTree(tree, (String) file.tag)));
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e instanceof IOException ? (IOException) e : new IOException(e);
        }
        if (!tmp.renameTo(image)) throw new IOException("cannot store the shared drive");
        writeSnapshot(new File(vmDir, SNAPSHOT), written);
        Io.writeText(source, signature);
        result.rebuilt = true;
        return result;
    }

    /** Removes everything prepared for this VM's share. */
    public static void clear(File vmDir) {
        for (String n : new String[]{IMAGE, IMAGE + ".tmp", SNAPSHOT, SOURCE}) {
            //noinspection ResultOfMethodCallIgnored
            new File(vmDir, n).delete();
        }
    }

    // ------------------------------------------------------------------ VM -> phone

    /** Result of copying guest changes back to the phone. */
    public static final class WriteBack {
        public int copied;
        public final List<String> failed = new ArrayList<>();
        /** Set when the drive could not be read at all (e.g. the guest reformatted it). */
        public String error;
    }

    /** Copies files the guest created or changed back into the picked folder. */
    public static WriteBack writeBack(Context c, Uri tree, File vmDir, boolean writable) {
        WriteBack result = new WriteBack();
        File image = image(vmDir);
        File snap = new File(vmDir, SNAPSHOT);
        if (!image.isFile() || !snap.isFile()) return result;
        ContentResolver cr = c.getContentResolver();
        File source = new File(vmDir, SOURCE);
        Map<String, long[]> before;
        boolean phoneUnchanged;
        try (Fat32Image.Reader reader = new Fat32Image.Reader(image)) {
            before = readSnapshot(snap);
            List<Fat32Image.Entry> changed = changed(before, reader.list());
            if (changed.isEmpty()) return result;

            // Has the folder on the phone changed since the drive was built from it? If it
            // has, the drive is out of date however this copy goes, and must be rebuilt.
            Fat32Image.Node listed = Fat32Image.Node.root();
            listTree(cr, tree, DocumentsContract.getTreeDocumentId(tree), listed);
            phoneUnchanged = source.isFile()
                    && signature(listed, writable).equals(Io.readText(source).trim());

            Map<String, Map<String, String>> children = new HashMap<>();
            String rootId = DocumentsContract.getTreeDocumentId(tree);
            for (Fat32Image.Entry e : changed) {
                try {
                    String[] parts = e.path.split("/");
                    String parentId = rootId;
                    for (int i = 0; i < parts.length - 1; i++) {
                        parentId = findOrCreate(cr, tree, parentId, parts[i], true, children);
                    }
                    String fileId = findOrCreate(cr, tree, parentId, parts[parts.length - 1],
                            false, children);
                    Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, fileId);
                    try (OutputStream out = cr.openOutputStream(doc, "wt")) {
                        if (out == null) throw new IOException("cannot write");
                        reader.copy(e, out);
                    }
                    before.put(e.path, stamp(e));
                    result.copied++;
                } catch (Exception ex) {
                    Log.w(TAG, "write back failed: " + e.path, ex);
                    result.failed.add(e.path);
                }
            }
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "shared drive unreadable", e);
            result.error = String.valueOf(e.getMessage());
            return result;
        }
        try {
            writeSnapshotMap(snap, before);
            if (result.failed.isEmpty() && phoneUnchanged) {
                // The phone now holds what the drive holds, so the image can be kept for the
                // next start instead of being copied again.
                Fat32Image.Node root = Fat32Image.Node.root();
                listTree(cr, tree, DocumentsContract.getTreeDocumentId(tree), root);
                Io.writeText(source, signature(root, writable));
            }
        } catch (IOException e) {
            Log.w(TAG, "share state not saved", e);
        }
        return result;
    }

    // ------------------------------------------------------------------ helpers

    /** Human-readable name of the picked folder. */
    public static String displayName(Context c, Uri tree) {
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            try (Cursor cur = c.getContentResolver().query(doc,
                    new String[]{Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (cur != null && cur.moveToFirst()) return cur.getString(0);
            }
        } catch (Exception ignored) {
            // fall through
        }
        String last = tree.getLastPathSegment();
        return last != null ? last : tree.toString();
    }

    /** Fills {@code parent} with the documents below {@code parentId}, recursively. */
    private static void listTree(ContentResolver cr, Uri tree, String parentId,
                                 Fat32Image.Node parent) throws IOException {
        Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        try (Cursor cur = cr.query(uri, new String[]{
                Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
            if (cur == null) throw new IOException("cannot list the shared folder");
            while (cur.moveToNext()) {
                String id = cur.getString(0);
                String name = cur.getString(1);
                if (!Fat32Image.validName(name) || hasName(parent, name)) continue;
                boolean isDir = Document.MIME_TYPE_DIR.equals(cur.getString(2));
                long size = cur.isNull(3) ? 0 : cur.getLong(3);
                long mtime = cur.isNull(4) ? 0 : cur.getLong(4);
                parent.children.add(new Fat32Image.Node(name, isDir, size, mtime, id));
            }
        } catch (SecurityException e) {
            throw new IOException("no access to the shared folder", e);
        }
        Collections.sort(parent.children, (a, b) -> a.name.compareTo(b.name));
        for (Fat32Image.Node n : parent.children) {
            if (n.dir) listTree(cr, tree, (String) n.tag, n);
        }
    }

    /** FAT names are case-insensitive: "a.txt" and "A.TXT" cannot both be on the drive. */
    private static boolean hasName(Fat32Image.Node dir, String name) {
        for (Fat32Image.Node n : dir.children) {
            if (n.name.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private static String findOrCreate(ContentResolver cr, Uri tree, String parentId,
                                       String name, boolean dir,
                                       Map<String, Map<String, String>> cache)
            throws IOException {
        Map<String, String> kids = cache.get(parentId);
        if (kids == null) {
            kids = new HashMap<>();
            Uri uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
            try (Cursor cur = cr.query(uri, new String[]{
                    Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME},
                    null, null, null)) {
                while (cur != null && cur.moveToNext()) kids.put(cur.getString(1), cur.getString(0));
            }
            cache.put(parentId, kids);
        }
        String id = kids.get(name);
        if (id == null) {
            // The drive is case-insensitive; reuse "Photo.JPG" for a guest's "photo.jpg".
            for (Map.Entry<String, String> k : kids.entrySet()) {
                if (k.getKey().equalsIgnoreCase(name)) id = k.getValue();
            }
        }
        if (id != null) return id;
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId);
        Uri created = DocumentsContract.createDocument(cr, parent,
                dir ? Document.MIME_TYPE_DIR : "application/octet-stream", name);
        if (created == null) throw new IOException("cannot create " + name);
        id = DocumentsContract.getDocumentId(created);
        kids.put(name, id);
        return id;
    }

    static long totalSize(Fat32Image.Node n) {
        long sum = n.size;
        for (Fat32Image.Node c : n.children) sum += totalSize(c);
        return sum;
    }

    /** Removes files FAT32 cannot hold and records their paths. */
    static void dropOversized(Fat32Image.Node dir, String prefix, List<String> skipped) {
        for (Iterator<Fat32Image.Node> it = dir.children.iterator(); it.hasNext(); ) {
            Fat32Image.Node n = it.next();
            if (n.dir) {
                dropOversized(n, prefix + n.name + "/", skipped);
            } else if (n.size > Fat32Image.MAX_FILE_SIZE) {
                skipped.add(prefix + n.name);
                it.remove();
            }
        }
    }

    /** Identifies the state of the folder on the phone; changes when any file does. */
    static String signature(Fat32Image.Node root, boolean writable) {
        StringBuilder sb = new StringBuilder();
        sb.append("format=").append(FORMAT).append(" writable=").append(writable).append('\n');
        describe(root, "", sb);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return Io.hex(md.digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void describe(Fat32Image.Node dir, String prefix, StringBuilder sb) {
        for (Fat32Image.Node n : dir.children) {
            if (n.dir) {
                sb.append("D\t").append(prefix).append(n.name).append('\n');
                describe(n, prefix + n.name + "/", sb);
            } else {
                sb.append("F\t").append(n.size).append('\t').append(n.mtime).append('\t')
                        .append(prefix).append(n.name).append('\n');
            }
        }
    }

    private static long[] stamp(Fat32Image.Entry e) {
        return new long[]{e.size, e.date, e.time};
    }

    /** Files that are new on the drive or whose size or write time changed. */
    static List<Fat32Image.Entry> changed(Map<String, long[]> before,
                                          List<Fat32Image.Entry> now) {
        // The guest may have changed the case of a name; compare the way FAT does.
        Map<String, long[]> known = new HashMap<>();
        for (Map.Entry<String, long[]> e : before.entrySet()) {
            known.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue());
        }
        List<Fat32Image.Entry> out = new ArrayList<>();
        for (Fat32Image.Entry e : now) {
            if (e.dir) continue;
            long[] old = known.get(e.path.toLowerCase(java.util.Locale.ROOT));
            if (old == null || old[0] != e.size || old[1] != e.date || old[2] != e.time) {
                out.add(e);
            }
        }
        return out;
    }

    static void writeSnapshot(File f, List<Fat32Image.Entry> entries) throws IOException {
        Map<String, long[]> map = new TreeMap<>();
        for (Fat32Image.Entry e : entries) {
            if (!e.dir) map.put(e.path, stamp(e));
        }
        writeSnapshotMap(f, map);
    }

    private static void writeSnapshotMap(File f, Map<String, long[]> files) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, long[]> e : files.entrySet()) {
            long[] s = e.getValue();
            sb.append(s[0]).append('\t').append(s[1]).append('\t').append(s[2]).append('\t')
                    .append(e.getKey()).append('\n');
        }
        Io.writeText(f, sb.toString());
    }

    static Map<String, long[]> readSnapshot(File f) throws IOException {
        Map<String, long[]> out = new TreeMap<>();
        for (String line : Io.readText(f).split("\n")) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\t", 4);
            if (p.length != 4) continue;
            try {
                out.put(p[3], new long[]{Long.parseLong(p[0]), Long.parseLong(p[1]),
                        Long.parseLong(p[2])});
            } catch (NumberFormatException ignored) {
                // skip a damaged line
            }
        }
        return out;
    }
}
