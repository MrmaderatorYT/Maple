package com.ccs.maple.util;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Builds and reads FAT32 disk images (one MBR partition, long file names).
 *
 * <p>The shared folder is handed to the guest as a USB stick. QEMU's own directory-backed FAT
 * driver is fixed at about 500 MB and is fragile when written to, so Maple writes a real FAT32
 * volume instead: {@link #create} lays a file tree out into an image, and {@link Reader} walks
 * an image after the guest has used it to find what it created or changed.
 */
public final class Fat32Image {
    /** FAT32 cannot hold a file of 4 GiB or more. */
    public static final long MAX_FILE_SIZE = 0xFFFFFFFFL;

    private static final int SECTOR = 512;
    private static final int PART_START = 2048;   // sectors; 1 MiB alignment
    private static final int RESERVED = 32;       // sectors before the first FAT
    private static final int MIN_CLUSTERS = 66000; // FAT32 needs at least 65525
    private static final int EOC = 0x0FFFFFFF;
    private static final int ATTR_SYSTEM = 0x04;
    private static final int ATTR_VOLUME = 0x08;
    private static final int ATTR_DIR = 0x10;
    private static final int ATTR_ARCHIVE = 0x20;
    private static final int ATTR_LFN = 0x0F;
    private static final String SHORT_EXTRA = "$%'-_@~`!(){}^#&";

    private Fat32Image() {
    }

    // ------------------------------------------------------------------ model

    /** A file or directory to put on the volume. */
    public static final class Node {
        public final String name;
        public final boolean dir;
        public final long size;
        /** Modification time, milliseconds since the epoch. */
        public final long mtime;
        /** Whatever the caller needs to open the file again (e.g. a document id). */
        public final Object tag;
        public final List<Node> children = new ArrayList<>();

        private byte[] shortName;
        private boolean needsLfn;
        private int firstCluster;
        private int clusters;
        private long written;

        public Node(String name, boolean dir, long size, long mtime, Object tag) {
            this.name = name;
            this.dir = dir;
            this.size = dir ? 0 : size;
            this.mtime = mtime;
            this.tag = tag;
        }

        public static Node root() {
            return new Node("", true, 0, 0, null);
        }
    }

    /** Supplies the bytes of a file while the image is being written. */
    public interface Source {
        InputStream open(Node file) throws IOException;
    }

    /** One file or directory found on a volume. */
    public static final class Entry {
        /** Path relative to the volume root, with '/' separators. */
        public final String path;
        public final boolean dir;
        public final long size;
        /** Raw FAT write date and time; only meaningful for comparing two listings. */
        public final int date;
        public final int time;
        private final int firstCluster;

        Entry(String path, boolean dir, long size, int date, int time, int firstCluster) {
            this.path = path;
            this.dir = dir;
            this.size = size;
            this.date = date;
            this.time = time;
            this.firstCluster = firstCluster;
        }
    }

    // ------------------------------------------------------------------ writer

    /**
     * Writes a new image holding the tree under {@code root}, with at least {@code freeBytes}
     * left for the guest to write to. Returns the files as they ended up on the volume.
     */
    public static List<Entry> create(File image, Node root, long freeBytes, String label,
                                     Source source) throws IOException {
        long content = totalSize(root);
        int clusterBytes = clusterSizeFor(content + freeBytes);
        int spc = clusterBytes / SECTOR;

        assignShortNames(root);
        List<Node> dirs = new ArrayList<>();
        List<Node> files = new ArrayList<>();
        collect(root, dirs, files);

        long next = 2;
        for (Node d : dirs) {
            int entries = (d == root ? 1 : 2);
            for (Node c : d.children) entries += 1 + lfnCount(c);
            d.clusters = (int) Math.max(1, ceilDiv((long) entries * 32, clusterBytes));
            d.firstCluster = (int) next;
            next += d.clusters;
        }
        for (Node f : files) {
            if (f.size > MAX_FILE_SIZE) throw new IOException("file too large for FAT32: " + f.name);
            f.clusters = (int) ceilDiv(f.size, clusterBytes);
            f.firstCluster = f.clusters == 0 ? 0 : (int) next;
            next += f.clusters;
        }
        long dataClusters = Math.max(MIN_CLUSTERS, (next - 2) + ceilDiv(freeBytes, clusterBytes));
        if (dataClusters > 0x0FFFFFF0L) throw new IOException("shared folder is too large");
        long fatSectors = ceilDiv((dataClusters + 2) * 4, SECTOR);
        long partSectors = RESERVED + 2 * fatSectors + dataClusters * spc;
        if (partSectors > 0xFFFFFFFFL) throw new IOException("shared folder is too large");
        long dataStart = ((long) PART_START + RESERVED + 2 * fatSectors) * SECTOR;

        try (RandomAccessFile raf = new RandomAccessFile(image, "rw")) {
            raf.setLength(0);
            raf.setLength((PART_START + partSectors) * SECTOR); // sparse: reads back as zeros

            byte[] buf = new byte[1 << 16];
            for (Node f : files) {
                if (f.clusters == 0) continue;
                raf.seek(dataStart + (long) (f.firstCluster - 2) * clusterBytes);
                long left = f.size;
                try (InputStream in = source.open(f)) {
                    if (in == null) throw new IOException("cannot read " + f.name);
                    while (left > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n < 0) break; // the file shrank since it was listed
                        raf.write(buf, 0, n);
                        left -= n;
                    }
                }
                f.written = f.size - left;
            }

            for (Node d : dirs) {
                raf.seek(dataStart + (long) (d.firstCluster - 2) * clusterBytes);
                raf.write(directoryBytes(d, d == root, parentCluster(root, d), clusterBytes,
                        label));
            }

            long used = 0;
            for (int copy = 0; copy < 2; copy++) {
                raf.seek(((long) PART_START + RESERVED + copy * fatSectors) * SECTOR);
                used = writeFat(raf, dirs, files, clusterBytes);
            }

            byte[] boot = bootSector(spc, partSectors, fatSectors, label);
            byte[] info = fsInfo(dataClusters - used, 2 + used);
            for (int base : new int[]{0, 6}) { // primary and backup copies
                raf.seek(((long) PART_START + base) * SECTOR);
                raf.write(boot);
                raf.write(info);
            }
            raf.seek(0);
            raf.write(mbr(partSectors));
        }

        List<Entry> out = new ArrayList<>();
        listWritten(root, "", out);
        return out;
    }

    private static long totalSize(Node n) {
        long sum = n.size;
        for (Node c : n.children) sum += totalSize(c);
        return sum;
    }

    /** Larger volumes use larger clusters so that the FAT stays small. */
    private static int clusterSizeFor(long bytes) {
        long gib = 1L << 30;
        if (bytes <= 8 * gib) return 4096;
        if (bytes <= 16 * gib) return 8192;
        if (bytes <= 32 * gib) return 16384;
        return 32768;
    }

    private static long ceilDiv(long a, long b) {
        return (a + b - 1) / b;
    }

    /** Directories breadth-first (root first), files in the order they will be laid out. */
    private static void collect(Node root, List<Node> dirs, List<Node> files) {
        dirs.add(root);
        for (int i = 0; i < dirs.size(); i++) {
            for (Node c : dirs.get(i).children) {
                if (c.dir) dirs.add(c);
                else files.add(c);
            }
        }
    }

    private static int parentCluster(Node root, Node dir) {
        if (dir == root) return 0;
        Node p = findParent(root, dir);
        // ".." of a first-level directory points at cluster 0, which means the root.
        return p == null || p == root ? 0 : p.firstCluster;
    }

    private static Node findParent(Node from, Node target) {
        for (Node c : from.children) {
            if (c == target) return from;
            if (c.dir) {
                Node p = findParent(c, target);
                if (p != null) return p;
            }
        }
        return null;
    }

    private static void listWritten(Node dir, String prefix, List<Entry> out) {
        for (Node c : dir.children) {
            String path = prefix + c.name;
            out.add(new Entry(path, c.dir, c.dir ? 0 : c.written, dosDate(c.mtime),
                    dosTime(c.mtime), c.firstCluster));
            if (c.dir) listWritten(c, path + "/", out);
        }
    }

    // ---- names

    private static void assignShortNames(Node dir) {
        Set<String> taken = new HashSet<>();
        for (Node c : dir.children) {
            if (isPlain83(c.name)) {
                c.shortName = pack83(c.name);
                c.needsLfn = false;
                taken.add(new String(c.shortName, StandardCharsets.ISO_8859_1));
            }
        }
        for (Node c : dir.children) {
            if (c.shortName == null) {
                c.shortName = alias(c.name, taken);
                c.needsLfn = true;
            }
            if (c.dir) assignShortNames(c);
        }
    }

    private static boolean shortChar(char ch) {
        return (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                || SHORT_EXTRA.indexOf(ch) >= 0;
    }

    /** True for names such as "README.TXT" that need no long-name entries. */
    private static boolean isPlain83(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot < 0 ? name : name.substring(0, dot);
        String ext = dot < 0 ? "" : name.substring(dot + 1);
        if (base.isEmpty() || base.length() > 8 || ext.length() > 3) return false;
        if (dot >= 0 && ext.isEmpty()) return false;
        for (int i = 0; i < base.length(); i++) if (!shortChar(base.charAt(i))) return false;
        for (int i = 0; i < ext.length(); i++) if (!shortChar(ext.charAt(i))) return false;
        return true;
    }

    private static byte[] pack83(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot < 0 ? name : name.substring(0, dot);
        String ext = dot < 0 ? "" : name.substring(dot + 1);
        return pack(base, ext);
    }

    private static byte[] pack(String base, String ext) {
        byte[] b = new byte[11];
        java.util.Arrays.fill(b, (byte) ' ');
        for (int i = 0; i < base.length() && i < 8; i++) b[i] = (byte) base.charAt(i);
        for (int i = 0; i < ext.length() && i < 3; i++) b[8 + i] = (byte) ext.charAt(i);
        return b;
    }

    private static String clean(String s) {
        StringBuilder sb = new StringBuilder();
        String up = s.toUpperCase(Locale.ROOT);
        for (int i = 0; i < up.length(); i++) {
            char ch = up.charAt(i);
            if (ch == ' ' || ch == '.') continue;
            sb.append(shortChar(ch) ? ch : '_');
        }
        return sb.toString();
    }

    /** "Long name.html" becomes "LONGNA~1.HTM", unique within its directory. */
    private static byte[] alias(String name, Set<String> taken) {
        int dot = name.lastIndexOf('.');
        String base = clean(dot <= 0 ? name : name.substring(0, dot));
        String ext = dot <= 0 ? "" : clean(name.substring(dot + 1));
        if (ext.length() > 3) ext = ext.substring(0, 3);
        if (base.isEmpty()) base = "_";
        for (int n = 1; ; n++) {
            String tail = "~" + n;
            String stem = base.length() > 8 - tail.length()
                    ? base.substring(0, 8 - tail.length()) : base;
            byte[] packed = pack(stem + tail, ext);
            if (taken.add(new String(packed, StandardCharsets.ISO_8859_1))) return packed;
        }
    }

    private static int lfnCount(Node n) {
        return n.needsLfn ? (int) ceilDiv(Math.min(n.name.length(), 255), 13) : 0;
    }

    private static int checksum(byte[] shortName) {
        int sum = 0;
        for (int i = 0; i < 11; i++) {
            sum = (((sum & 1) << 7) + (sum >> 1) + (shortName[i] & 0xFF)) & 0xFF;
        }
        return sum;
    }

    // ---- on-disk structures

    private static void le16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }

    private static void le32(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    static int dosDate(long millis) {
        Calendar c = new GregorianCalendar();
        c.setTimeInMillis(millis);
        int year = Math.max(1980, Math.min(2107, c.get(Calendar.YEAR)));
        return ((year - 1980) << 9) | ((c.get(Calendar.MONTH) + 1) << 5)
                | c.get(Calendar.DAY_OF_MONTH);
    }

    static int dosTime(long millis) {
        Calendar c = new GregorianCalendar();
        c.setTimeInMillis(millis);
        if (c.get(Calendar.YEAR) < 1980) return 0;
        return (c.get(Calendar.HOUR_OF_DAY) << 11) | (c.get(Calendar.MINUTE) << 5)
                | (c.get(Calendar.SECOND) / 2);
    }

    private static void shortEntry(byte[] out, int off, byte[] name, int attr, int cluster,
                                   long size, long mtime) {
        System.arraycopy(name, 0, out, off, 11);
        out[off + 11] = (byte) attr;
        int date = dosDate(mtime);
        int time = dosTime(mtime);
        le16(out, off + 14, time); // created
        le16(out, off + 16, date);
        le16(out, off + 18, date); // last access
        le16(out, off + 20, cluster >>> 16);
        le16(out, off + 22, time); // written
        le16(out, off + 24, date);
        le16(out, off + 26, cluster & 0xFFFF);
        le32(out, off + 28, size);
    }

    private static byte[] directoryBytes(Node dir, boolean isRoot, int parentCluster,
                                         int clusterBytes, String label) {
        byte[] out = new byte[dir.clusters * clusterBytes];
        int off = 0;
        long now = System.currentTimeMillis();
        if (isRoot) {
            shortEntry(out, off, labelBytes(label), ATTR_VOLUME, 0, 0, now);
            off += 32;
        } else {
            byte[] dot = pack(".", "");
            byte[] dotdot = pack("..", "");
            shortEntry(out, off, dot, ATTR_DIR, dir.firstCluster, 0, dir.mtime);
            shortEntry(out, off + 32, dotdot, ATTR_DIR, parentCluster, 0, dir.mtime);
            off += 64;
        }
        for (Node c : dir.children) {
            int parts = lfnCount(c);
            if (parts > 0) {
                String name = c.name.length() > 255 ? c.name.substring(0, 255) : c.name;
                int sum = checksum(c.shortName);
                for (int seq = parts; seq >= 1; seq--) {
                    out[off] = (byte) (seq | (seq == parts ? 0x40 : 0));
                    out[off + 11] = ATTR_LFN;
                    out[off + 13] = (byte) sum;
                    for (int i = 0; i < 13; i++) {
                        int idx = (seq - 1) * 13 + i;
                        int unit = idx < name.length() ? name.charAt(idx)
                                : idx == name.length() ? 0 : 0xFFFF;
                        int pos = i < 5 ? 1 + i * 2 : i < 11 ? 14 + (i - 5) * 2 : 28 + (i - 11) * 2;
                        le16(out, off + pos, unit);
                    }
                    off += 32;
                }
            }
            shortEntry(out, off, c.shortName, c.dir ? ATTR_DIR : ATTR_ARCHIVE, c.firstCluster,
                    c.dir ? 0 : c.written, c.mtime);
            off += 32;
        }
        return out;
    }

    private static byte[] labelBytes(String label) {
        String l = clean(label == null ? "" : label);
        if (l.isEmpty()) l = "MAPLE";
        byte[] b = new byte[11];
        java.util.Arrays.fill(b, (byte) ' ');
        for (int i = 0; i < l.length() && i < 11; i++) b[i] = (byte) l.charAt(i);
        return b;
    }

    /** Writes one FAT; every allocation is a contiguous run. Returns the clusters in use. */
    private static long writeFat(RandomAccessFile raf, List<Node> dirs, List<Node> files,
                                 int clusterBytes) throws IOException {
        byte[] buf = new byte[1 << 16];
        int[] state = {0};       // bytes used in buf
        long[] cluster = {2};    // next FAT index to be written
        le32(buf, 0, 0x0FFFFFF8L);
        le32(buf, 4, EOC);
        state[0] = 8;
        long used = 0;
        List<Node> all = new ArrayList<>(dirs);
        all.addAll(files);
        for (Node n : all) {
            int count = n.dir ? n.clusters : (int) ceilDiv(n.written, clusterBytes);
            if (count == 0) continue;
            // Clusters reserved for a file that turned out shorter stay free (zero).
            long skip = n.firstCluster - cluster[0];
            for (long i = 0; i < skip; i++) putFat(raf, buf, state, 0);
            for (int i = 0; i < count; i++) {
                putFat(raf, buf, state, i == count - 1 ? EOC : n.firstCluster + i + 1);
            }
            cluster[0] = n.firstCluster + count;
            used += count;
        }
        raf.write(buf, 0, state[0]);
        return used;
    }

    private static void putFat(RandomAccessFile raf, byte[] buf, int[] state, long value)
            throws IOException {
        if (state[0] == buf.length) {
            raf.write(buf, 0, buf.length);
            state[0] = 0;
        }
        le32(buf, state[0], value);
        state[0] += 4;
    }

    private static byte[] bootSector(int spc, long partSectors, long fatSectors, String label) {
        byte[] b = new byte[SECTOR];
        b[0] = (byte) 0xEB;
        b[1] = 0x58;
        b[2] = (byte) 0x90;
        System.arraycopy("MSWIN4.1".getBytes(StandardCharsets.US_ASCII), 0, b, 3, 8);
        le16(b, 11, SECTOR);
        b[13] = (byte) spc;
        le16(b, 14, RESERVED);
        b[16] = 2;                 // number of FATs
        b[21] = (byte) 0xF8;       // fixed disk
        le16(b, 24, 63);           // sectors per track
        le16(b, 26, 255);          // heads
        le32(b, 28, PART_START);   // hidden sectors
        le32(b, 32, partSectors);
        le32(b, 36, fatSectors);
        le32(b, 44, 2);            // root directory cluster
        le16(b, 48, 1);            // FSInfo sector
        le16(b, 50, 6);            // backup boot sector
        b[64] = (byte) 0x80;       // drive number
        b[66] = 0x29;              // extended boot signature
        le32(b, 67, System.currentTimeMillis() / 1000);
        System.arraycopy(labelBytes(label), 0, b, 71, 11);
        System.arraycopy("FAT32   ".getBytes(StandardCharsets.US_ASCII), 0, b, 82, 8);
        b[510] = 0x55;
        b[511] = (byte) 0xAA;
        return b;
    }

    private static byte[] fsInfo(long freeClusters, long nextFree) {
        byte[] b = new byte[SECTOR];
        le32(b, 0, 0x41615252L);
        le32(b, 484, 0x61417272L);
        le32(b, 488, freeClusters);
        le32(b, 492, nextFree);
        b[510] = 0x55;
        b[511] = (byte) 0xAA;
        return b;
    }

    private static byte[] mbr(long partSectors) {
        byte[] b = new byte[SECTOR];
        le32(b, 440, System.currentTimeMillis() / 1000); // disk signature
        int e = 446;
        b[e + 1] = (byte) 0xFE;  // CHS values that mean "use the LBA fields"
        b[e + 2] = (byte) 0xFF;
        b[e + 3] = (byte) 0xFF;
        b[e + 4] = 0x0C;         // FAT32, LBA
        b[e + 5] = (byte) 0xFE;
        b[e + 6] = (byte) 0xFF;
        b[e + 7] = (byte) 0xFF;
        le32(b, e + 8, PART_START);
        le32(b, e + 12, partSectors);
        b[510] = 0x55;
        b[511] = (byte) 0xAA;
        return b;
    }

    // ------------------------------------------------------------------ reader

    /** Reads a FAT32 volume, whether it has a partition table or not. */
    public static final class Reader implements Closeable {
        private static final int MAX_DEPTH = 40;
        private static final int MAX_ENTRIES = 500000;

        private final RandomAccessFile raf;
        private final long fatStart;
        private final long dataStart;
        private final int clusterBytes;
        private final long clusterCount;
        private final int rootCluster;
        private final byte[] fatBlock = new byte[4096];
        private long fatBlockPos = -1;

        public Reader(File image) throws IOException {
            raf = new RandomAccessFile(image, "r");
            try {
                byte[] s = new byte[SECTOR];
                readAt(0, s, s.length);
                long part = 0;
                if (!isFat32Boot(s)) {
                    part = u32(s, 446 + 8) * SECTOR;
                    if (part <= 0 || part >= raf.length()) {
                        throw new IOException("no FAT32 volume on the shared drive");
                    }
                    readAt(part, s, s.length);
                    if (!isFat32Boot(s)) {
                        throw new IOException("the shared drive is no longer FAT32");
                    }
                }
                int bps = u16(s, 11);
                int spc = s[13] & 0xFF;
                int reserved = u16(s, 14);
                int fats = s[16] & 0xFF;
                long total = u32(s, 32);
                long fatSize = u32(s, 36);
                if (bps < 512 || bps > 4096 || spc == 0 || fats == 0 || fatSize == 0) {
                    throw new IOException("damaged FAT32 volume");
                }
                clusterBytes = bps * spc;
                fatStart = part + (long) reserved * bps;
                dataStart = fatStart + fats * fatSize * bps;
                clusterCount = (total * bps - (dataStart - part)) / clusterBytes;
                rootCluster = (int) u32(s, 44);
            } catch (IOException | RuntimeException e) {
                raf.close();
                throw e;
            }
        }

        private static boolean isFat32Boot(byte[] s) {
            return (s[510] & 0xFF) == 0x55 && (s[511] & 0xFF) == 0xAA
                    && s[82] == 'F' && s[83] == 'A' && s[84] == 'T' && s[85] == '3'
                    && s[86] == '2';
        }

        private void readAt(long pos, byte[] buf, int len) throws IOException {
            raf.seek(pos);
            raf.readFully(buf, 0, len);
        }

        private boolean valid(long cluster) {
            return cluster >= 2 && cluster < clusterCount + 2;
        }

        private int fatEntry(long cluster) throws IOException {
            long pos = fatStart + cluster * 4;
            long block = pos - (pos % fatBlock.length);
            if (block != fatBlockPos) {
                raf.seek(block);
                int n = 0;
                while (n < fatBlock.length) {
                    int r = raf.read(fatBlock, n, fatBlock.length - n);
                    if (r < 0) break;
                    n += r;
                }
                fatBlockPos = block;
            }
            return (int) (u32(fatBlock, (int) (pos - block)) & 0x0FFFFFFF);
        }

        /** Every file and directory on the volume; system folders are left out. */
        public List<Entry> list() throws IOException {
            List<Entry> out = new ArrayList<>();
            walk(rootCluster, "", 0, out);
            return out;
        }

        private byte[] readChain(long first, long maxBytes) throws IOException {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[clusterBytes];
            long cluster = first;
            long steps = 0;
            while (valid(cluster) && bos.size() < maxBytes && steps++ <= clusterCount) {
                readAt(dataStart + (cluster - 2) * clusterBytes, buf, buf.length);
                bos.write(buf, 0, buf.length);
                cluster = fatEntry(cluster);
            }
            return bos.toByteArray();
        }

        private void walk(long dirCluster, String prefix, int depth, List<Entry> out)
                throws IOException {
            if (depth > MAX_DEPTH) return;
            byte[] d = readChain(dirCluster, 32L * 65536 * 4);
            StringBuilder lfn = new StringBuilder();
            int lfnSum = -1;
            for (int off = 0; off + 32 <= d.length; off += 32) {
                int first = d[off] & 0xFF;
                if (first == 0) break;
                int attr = d[off + 11] & 0xFF;
                if (first == 0xE5) {
                    lfn.setLength(0);
                    lfnSum = -1;
                    continue;
                }
                if ((attr & 0x3F) == ATTR_LFN) {
                    if ((first & 0x40) != 0) lfn.setLength(0);
                    lfnSum = d[off + 13] & 0xFF;
                    StringBuilder part = new StringBuilder();
                    for (int i = 0; i < 13; i++) {
                        int pos = i < 5 ? 1 + i * 2 : i < 11 ? 14 + (i - 5) * 2 : 28 + (i - 11) * 2;
                        int unit = u16(d, off + pos);
                        if (unit == 0 || unit == 0xFFFF) break;
                        part.append((char) unit);
                    }
                    lfn.insert(0, part); // parts are stored last to first
                    continue;
                }
                String longName = lfn.length() > 0 && lfnSum == checksum83(d, off)
                        ? lfn.toString() : null;
                lfn.setLength(0);
                lfnSum = -1;
                if ((attr & ATTR_VOLUME) != 0) continue;
                String name = longName != null ? longName : shortName(d, off);
                if (name.equals(".") || name.equals("..")) continue;
                // "System Volume Information", "$RECYCLE.BIN" and the like stay in the guest.
                if ((attr & ATTR_SYSTEM) != 0) continue;
                if (!validName(name)) continue;
                boolean isDir = (attr & ATTR_DIR) != 0;
                int cluster = (u16(d, off + 20) << 16) | u16(d, off + 26);
                long size = isDir ? 0 : u32(d, off + 28);
                String path = prefix + name;
                if (out.size() >= MAX_ENTRIES) throw new IOException("too many files");
                out.add(new Entry(path, isDir, size, u16(d, off + 24), u16(d, off + 22),
                        cluster));
                if (isDir && valid(cluster) && cluster != dirCluster) {
                    walk(cluster, path + "/", depth + 1, out);
                }
            }
        }

        private static int checksum83(byte[] d, int off) {
            byte[] n = new byte[11];
            System.arraycopy(d, off, n, 0, 11);
            return checksum(n);
        }

        private static String shortName(byte[] d, int off) {
            int nt = d[off + 12] & 0xFF;
            String base = new String(d, off, 8, StandardCharsets.ISO_8859_1).trim();
            String ext = new String(d, off + 8, 3, StandardCharsets.ISO_8859_1).trim();
            if (!base.isEmpty() && base.charAt(0) == 0x05) base = (char) 0xE5 + base.substring(1);
            if ((nt & 0x08) != 0) base = base.toLowerCase(Locale.ROOT);
            if ((nt & 0x10) != 0) ext = ext.toLowerCase(Locale.ROOT);
            return ext.isEmpty() ? base : base + "." + ext;
        }

        /** Copies the contents of a file to {@code out}. */
        public void copy(Entry e, OutputStream out) throws IOException {
            if (e.dir) throw new IOException(e.path + " is a directory");
            byte[] buf = new byte[clusterBytes];
            long left = e.size;
            long cluster = e.firstCluster;
            long steps = 0;
            while (left > 0) {
                if (!valid(cluster) || steps++ > clusterCount) {
                    throw new IOException("damaged file on the shared drive: " + e.path);
                }
                int n = (int) Math.min(left, clusterBytes);
                readAt(dataStart + (cluster - 2) * clusterBytes, buf, n);
                out.write(buf, 0, n);
                left -= n;
                cluster = fatEntry(cluster);
            }
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16)
                | ((b[off + 3] & 0xFFL) << 24);
    }

    /** A name that is safe to use as a single path component. */
    public static boolean validName(String name) {
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf('\0') < 0;
    }
}
