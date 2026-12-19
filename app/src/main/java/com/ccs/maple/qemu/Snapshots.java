package com.ccs.maple.qemu;

import android.content.Context;

import com.ccs.maple.model.VmConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Saved states ("snapshots") of a VM: the disk contents together with memory and device state.
 * They live inside the VM's qcow2 disk and are listed either through the running QEMU or, for
 * a stopped VM, with qemu-img.
 */
public final class Snapshots {

    public static final class Info {
        public final String id;
        public final String name;
        /** Size of the saved memory and device state in bytes. */
        public final long stateSize;
        /** When the snapshot was taken, seconds since the epoch. */
        public final long dateSec;
        /** How long the VM had been running, in seconds. */
        public final long clockSec;

        Info(String id, String name, long stateSize, long dateSec, long clockSec) {
            this.id = id;
            this.name = name;
            this.stateSize = stateSize;
            this.dateSec = dateSec;
            this.clockSec = clockSec;
        }

        /** What to pass to savevm/loadvm/delvm: the name when it is a plain word, else the id. */
        public String ref() {
            return name.equals(sanitizeTag(name)) ? name : id;
        }
    }

    private Snapshots() {
    }

    /** Makes a snapshot name safe for QEMU's monitor: one word of letters, digits, ". _ -". */
    public static String sanitizeTag(String name) {
        if (name == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < 60; i++) {
            char ch = name.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '.' || ch == '_' || ch == '-';
            if (ok) {
                sb.append(ch);
            } else if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '_') {
                sb.append('_');
            }
        }
        while (sb.length() > 0 && sb.charAt(sb.length() - 1) == '_') sb.setLength(sb.length() - 1);
        // A purely numeric name would be taken for a snapshot id.
        if (sb.length() > 0 && sb.toString().matches("[0-9]+")) sb.insert(0, "s");
        return sb.toString();
    }

    /** Parses the "snapshots" array of an image description; newest first. */
    public static List<Info> parse(JSONArray arr) {
        List<Info> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String name = o.optString("name", "");
            // The automatic "resume where I left off" state is managed by Maple itself.
            if (VmConfig.SUSPEND_TAG.equals(name)) continue;
            out.add(new Info(o.optString("id", ""), name, o.optLong("vm-state-size", 0),
                    o.optLong("date-sec", 0), o.optLong("vm-clock-sec", 0)));
        }
        Collections.sort(out, (a, b) -> Long.compare(b.dateSec, a.dateSec));
        return out;
    }

    /** Extracts the main disk's snapshots from a QMP {@code query-block} reply. */
    public static List<Info> fromQueryBlock(JSONObject reply) {
        JSONArray devices = reply.optJSONArray("return");
        if (devices == null) return new ArrayList<>();
        for (int i = 0; i < devices.length(); i++) {
            JSONObject d = devices.optJSONObject(i);
            if (d == null || !"hd0".equals(d.optString("device"))) continue;
            JSONObject inserted = d.optJSONObject("inserted");
            JSONObject image = inserted != null ? inserted.optJSONObject("image") : null;
            return parse(image != null ? image.optJSONArray("snapshots") : null);
        }
        return new ArrayList<>();
    }

    /** The VM's own qcow2 disk, or null when it uses an external image or has no disk. */
    public static File internalDisk(VmConfig vm, File vmDir) {
        if (!vm.diskUri.isEmpty() || vm.diskFile.isEmpty()) return null;
        File f = new File(vmDir, vm.diskFile);
        return f.isFile() ? f : null;
    }

    /** Lists the snapshots of a stopped VM. */
    public static List<Info> listOffline(Context c, File disk) throws IOException {
        String out = QemuAssets.qemuImg(c, "info", "--output=json", disk.getAbsolutePath());
        int brace = out.indexOf('{');
        if (brace < 0) return new ArrayList<>();
        try {
            return parse(new JSONObject(out.substring(brace)).optJSONArray("snapshots"));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Deletes a snapshot of a stopped VM from every image that takes part in snapshots. */
    public static void deleteOffline(Context c, File vmDir, File disk, Info snap)
            throws IOException {
        QemuAssets.qemuImg(c, "snapshot", "-d", snap.name, disk.getAbsolutePath());
        File vars = new File(vmDir, "efivars.qcow2");
        if (vars.isFile()) {
            try {
                QemuAssets.qemuImg(c, "snapshot", "-d", snap.name, vars.getAbsolutePath());
            } catch (IOException ignored) {
                // The firmware variable store may predate the snapshot.
            }
        }
    }
}
