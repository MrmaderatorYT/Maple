package com.ccs.maple.model;

import android.content.Context;

import com.ccs.maple.util.Io;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Loads and saves VM definitions under filesDir/vms. */
public final class VmStore {
    /**
     * Present in the directory of a VM whose files are still being copied. If the app is killed
     * meanwhile, {@link #incomplete()} finds the leftovers.
     */
    private static final String INCOMPLETE = ".incomplete";

    private final File root;

    public VmStore(Context context) {
        root = new File(context.getFilesDir(), "vms");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
    }

    public File dir(String id) {
        File d = new File(root, id);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public File dir(VmConfig c) {
        return dir(c.id);
    }

    /** Creates the directory of a VM that takes a while to fill; ends with {@link #complete}. */
    public File dirForCopy(String id) throws IOException {
        File d = dir(id);
        Io.writeText(new File(d, INCOMPLETE), "");
        return d;
    }

    /** Stores the settings of a VM made with {@link #dirForCopy} and puts it on the list. */
    public void complete(VmConfig c) throws IOException {
        save(c);
        if (!new File(dir(c), INCOMPLETE).delete()) throw new IOException("cannot finish the copy");
    }

    /** Directories of copies that were cut short. */
    public List<String> incomplete() {
        List<String> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        for (int i = 0; dirs != null && i < dirs.length; i++) {
            if (new File(dirs[i], INCOMPLETE).isFile()) out.add(dirs[i].getName());
        }
        return out;
    }

    public synchronized List<VmConfig> list() {
        List<VmConfig> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                File f = new File(d, "config.json");
                if (!f.isFile() || new File(d, INCOMPLETE).exists()) continue;
                try {
                    out.add(VmConfig.fromJson(new JSONObject(Io.readText(f))));
                } catch (Exception ignored) {
                    // A corrupt definition is skipped rather than taking the list down.
                }
            }
        }
        Collections.sort(out, (a, b) -> a.name.compareToIgnoreCase(b.name));
        return out;
    }

    public synchronized VmConfig get(String id) {
        if (id == null) return null;
        File f = new File(new File(root, id), "config.json");
        if (!f.isFile()) return null;
        try {
            return VmConfig.fromJson(new JSONObject(Io.readText(f)));
        } catch (Exception e) {
            return null;
        }
    }

    public synchronized void save(VmConfig c) {
        try {
            File d = dir(c.id);
            File tmp = new File(d, "config.json.tmp");
            Io.writeText(tmp, c.toJson().toString(2));
            if (!tmp.renameTo(new File(d, "config.json"))) {
                throw new IOException("rename failed");
            }
        } catch (Exception e) {
            throw new RuntimeException("Cannot save VM " + c.name, e);
        }
    }

    /** {@code name}, or "name (2)" and so on if another VM is already called that. */
    public String uniqueName(String name) {
        String base = name.isEmpty() ? "VM" : name;
        String candidate = base;
        List<VmConfig> all = list();
        for (int n = 2; ; n++) {
            boolean taken = false;
            for (VmConfig other : all) {
                if (other.name.equalsIgnoreCase(candidate)) taken = true;
            }
            if (!taken) return candidate;
            candidate = base + " (" + n + ")";
        }
    }

    public synchronized void delete(String id) {
        Io.deleteRecursive(new File(root, id));
    }
}
