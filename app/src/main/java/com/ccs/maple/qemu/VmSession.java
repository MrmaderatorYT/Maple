package com.ccs.maple.qemu;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import com.ccs.maple.R;
import com.ccs.maple.model.OsType;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.util.Io;
import com.ccs.maple.util.SharedFolder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** One running QEMU process and its control channel. */
public final class VmSession implements QmpClient.EventListener {
    private static final String TAG = "MapleVm";

    public enum State {STARTING, RUNNING, PAUSED, STOPPING, STOPPED}

    public static final int PAUSE_USER = 1;
    public static final int PAUSE_THERMAL = 2;

    public interface Listener {
        void onVmStateChanged(VmSession session);

        void onVmMessage(VmSession session, String message);
    }

    public final VmConfig vm;
    private final Context app;
    private final VmStore store;
    private final File vmDir;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();

    private volatile State state = State.STOPPED;
    private volatile int pid = -1;
    private volatile QmpClient qmp;
    private volatile String vncSocket;
    private volatile String qmpSocket;
    private volatile int cpus = 1;
    private volatile boolean relativePointer;
    private volatile boolean linkUp = true;
    private volatile int pauseMask;
    private volatile float[] vcpuLoad = new float[0];
    private volatile String lastError;
    private volatile boolean resumedState;
    private volatile boolean stopRequested;
    /** Why the last "suspend and stop" failed, until a screen has shown it. */
    private String suspendError;
    private volatile Thread monitor;
    private volatile long startedAt;

    // Devices plugged in while the VM runs (never part of a saved state).
    private final Object plugLock = new Object();
    private final Set<String> deletedDevices = new HashSet<>();
    private final Map<String, UsbAttachment> usb = new LinkedHashMap<>();
    private volatile String usbBus;
    private volatile String storageUsbBus;
    private volatile SerialConsole serial;
    private boolean shareReady;
    private boolean shareAttached;
    private int usbCounter;
    /** The disc inserted at run time (a block node and the descriptor set behind it). */
    private String cdNode;
    private int cdFdset;
    private int cdCounter;

    /** A USB device of the phone that has been handed to the guest. */
    private static final class UsbAttachment {
        final UsbDevice device;
        final UsbDeviceConnection conn;
        String qdev;
        int fdset;
        boolean plugged;

        UsbAttachment(UsbDevice device, UsbDeviceConnection conn) {
            this.device = device;
            this.conn = conn;
        }
    }

    public VmSession(Context context, VmConfig vm) {
        this.app = context.getApplicationContext();
        this.vm = vm;
        this.store = new VmStore(app);
        this.vmDir = store.dir(vm);
    }

    // ------------------------------------------------------------------ accessors

    public State state() {
        return state;
    }

    public boolean isAlive() {
        return state != State.STOPPED;
    }

    public String vncSocket() {
        return vncSocket;
    }

    public int cpus() {
        return cpus;
    }

    public boolean relativePointer() {
        return relativePointer;
    }

    public boolean linkUp() {
        return linkUp;
    }

    public int pauseMask() {
        return pauseMask;
    }

    public float[] vcpuLoad() {
        return vcpuLoad;
    }

    /** How long the VM has been switched on, in milliseconds; 0 while it is off. */
    public long uptimeMs() {
        return isAlive() && startedAt > 0 ? SystemClock.elapsedRealtime() - startedAt : 0;
    }

    /** The memory QEMU takes up on the phone right now, in bytes; 0 if not known. */
    public long memoryBytes() {
        int child = pid;
        if (child <= 0) return 0;
        try {
            for (String line : Io.readText(new File("/proc/" + child + "/status")).split("\n")) {
                if (line.startsWith("VmRSS:")) {
                    return Long.parseLong(line.replaceAll("[^0-9]", "")) * 1024;
                }
            }
        } catch (IOException | NumberFormatException ignored) {
            // the process has just ended
        }
        return 0;
    }

    public String lastError() {
        return lastError;
    }

    public File logFile() {
        return new File(vmDir, "qemu.log");
    }

    public void addListener(Listener l) {
        listeners.addIfAbsent(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private final Object stateLock = new Object();

    private void setState(State s) {
        synchronized (stateLock) {
            state = s;
        }
        announceState();
    }

    /** Changes the state only if it is still {@code from}; QEMU may have exited meanwhile. */
    private boolean setStateIf(State from, State to) {
        synchronized (stateLock) {
            if (state != from) return false;
            state = to;
        }
        announceState();
        return true;
    }

    private void announceState() {
        for (Listener l : listeners) l.onVmStateChanged(this);
        VmService.notifyChanged();
    }

    /**
     * The reason why "suspend and stop" failed and the VM was kept running, or null. Returned
     * once, so that only one screen reports it.
     */
    public synchronized String takeSuspendError() {
        String e = suspendError;
        suspendError = null;
        return e;
    }

    private synchronized void setSuspendError(String e) {
        suspendError = e;
    }

    private void message(String text) {
        for (Listener l : listeners) l.onVmMessage(this, text);
    }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void start() {
        if (state != State.STOPPED) return;
        stopRequested = false;
        lastError = null;
        suspendError = null;
        pauseMask = 0;
        linkUp = true;
        startedAt = 0;
        setState(State.STARTING);
        Thread t = new Thread(this::startBlocking, "vm-start");
        t.start();
    }

    private void startBlocking() {
        prepareShare();
        QemuCommandBuilder.Result cmd;
        try {
            cmd = new QemuCommandBuilder(app, vm, vmDir).build();
        } catch (Exception e) {
            Log.e(TAG, "build failed", e);
            lastError = e.getMessage();
            setState(State.STOPPED);
            VmService.onSessionStopped(this);
            return;
        }
        vncSocket = cmd.vncSocket;
        qmpSocket = cmd.qmpSocket;
        cpus = cmd.cpus;
        relativePointer = cmd.relativePointer;
        resumedState = cmd.resumesSavedState;
        usbBus = cmd.usbBus;
        storageUsbBus = cmd.storageUsbBus;
        if (!vm.bootSnapshot.isEmpty()) {
            // "Start from this snapshot" applies to one start only.
            vm.bootSnapshot = "";
            store.save(vm);
        }

        int[] keep = new int[cmd.fds.size()];
        for (int i = 0; i < keep.length; i++) keep[i] = cmd.fds.get(i).getFd();
        File log = logFile();
        try {
            Io.writeText(new File(vmDir, "cmdline.txt"), String.join(" ", cmd.argv));
        } catch (IOException ignored) {
            // diagnostics only
        }
        int child = NativeBridge.spawn(cmd.exe, cmd.argv.toArray(new String[0]),
                cmd.env.toArray(new String[0]), keep, log.getAbsolutePath(),
                vmDir.getAbsolutePath());
        for (ParcelFileDescriptor fd : cmd.fds) {
            try {
                fd.close();
            } catch (IOException ignored) {
                // nothing to do
            }
        }
        if (child <= 0) {
            lastError = app.getString(R.string.err_spawn);
            setState(State.STOPPED);
            VmService.onSessionStopped(this);
            return;
        }
        pid = child;
        startedAt = SystemClock.elapsedRealtime();
        if (cmd.serialSocket != null) {
            SerialConsole console = new SerialConsole(cmd.serialSocket);
            serial = console;
            console.start();
        }
        for (String w : cmd.warnings) message(w);

        Thread waiter = new Thread(() -> onExit(NativeBridge.waitFor(child)), "vm-wait");
        waiter.start();

        // The QMP socket appears once QEMU has parsed its command line.
        QmpClient client = null;
        long deadline = SystemClock.elapsedRealtime() + 30000;
        while (state == State.STARTING && SystemClock.elapsedRealtime() < deadline) {
            if (new File(cmd.qmpSocket).exists()) {
                QmpClient c = new QmpClient();
                try {
                    c.connect(cmd.qmpSocket);
                    client = c;
                    break;
                } catch (IOException e) {
                    c.close();
                }
            }
            SystemClock.sleep(120);
        }
        if (state != State.STARTING) return; // process already died; onExit reported it
        if (client == null) {
            lastError = app.getString(R.string.err_qmp);
            NativeBridge.kill(child, 9);
            return;
        }
        client.setListener(this);
        qmp = client;
        synchronized (plugLock) {
            attachShare(client);
        }

        if (resumedState) {
            // The snapshot has been consumed; a later crash must cold boot.
            vm.hasSuspendState = false;
            store.save(vm);
        }
        vm.lastUsed = System.currentTimeMillis();
        store.save(vm);

        setState(pauseMask != 0 ? State.PAUSED : State.RUNNING);
        if (pauseMask != 0) {
            try {
                client.execute("stop");
            } catch (IOException ignored) {
                // will be retried by the next pause request
            }
        }
        startMonitor();
    }

    private void startMonitor() {
        Thread mon = new Thread(this::monitorLoop, "vm-monitor");
        mon.setDaemon(true);
        monitor = mon;
        mon.start();
    }

    private void onExit(int code) {
        Log.i(TAG, vm.name + " exited with " + code);
        QmpClient c = qmp;
        qmp = null;
        if (c != null) c.close();
        pid = -1;
        if (vncSocket != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(vncSocket).delete();
        }
        if (qmpSocket != null) {
            //noinspection ResultOfMethodCallIgnored
            new File(qmpSocket).delete();
        }
        if (!stopRequested && code != 0) {
            String tail = Io.tail(logFile(), 600).trim();
            if (lastError == null) {
                lastError = tail.isEmpty() ? app.getString(R.string.err_exit, code) : tail;
            }
            if (resumedState && SystemClock.elapsedRealtime() - startedAt < 20000) {
                // The saved state could not be restored (hardware changed?). Drop it so the
                // next start is a normal boot.
                vm.hasSuspendState = false;
                store.save(vm);
                lastError = app.getString(R.string.err_resume_failed) + "\n" + lastError;
            }
        }
        vcpuLoad = new float[0];
        SerialConsole console = serial;
        serial = null;
        if (console != null) console.close();
        synchronized (plugLock) {
            shareAttached = false;
            cdNode = null;
            for (UsbAttachment a : usb.values()) a.conn.close();
            usb.clear();
        }
        saveShare();
        setState(State.STOPPED);
        VmService.onSessionStopped(this);
    }

    // ------------------------------------------------------------------ shared folder

    /** Brings the shared drive's image up to date with the folder on the phone. */
    private void prepareShare() {
        shareReady = false;
        if (vm.sharedUri.isEmpty() || vm.os == OsType.DOS) return;
        try {
            SharedFolder.Prepared p = SharedFolder.prepare(app, Uri.parse(vm.sharedUri), vmDir,
                    vm.sharedWritable);
            shareReady = true;
            if (p.recovered != null) reportWriteBack(p.recovered);
            if (p.outdated) message(app.getString(R.string.share_outdated));
            if (!p.skipped.isEmpty()) {
                message(app.getString(R.string.share_skipped, String.join(", ", p.skipped)));
            }
        } catch (SharedFolder.NoSpaceException e) {
            message(app.getString(R.string.share_no_space, Io.humanSize(e.needed)));
        } catch (SharedFolder.UnsavedChangesException e) {
            message(app.getString(R.string.share_other_unsaved));
        } catch (Exception e) {
            Log.w(TAG, "share preparation failed", e);
            message(app.getString(R.string.share_failed, String.valueOf(e.getMessage())));
        }
    }

    /** Copies files the guest created or changed back into the picked folder. */
    private void saveShare() {
        if (vm.sharedUri.isEmpty() || !vm.sharedWritable || !shareReady) return;
        reportWriteBack(SharedFolder.writeBack(app, Uri.parse(vm.sharedUri), vmDir, true));
    }

    private void reportWriteBack(SharedFolder.WriteBack r) {
        if (r.error != null) message(app.getString(R.string.share_unreadable, r.error));
        if (r.copied > 0) message(app.getString(R.string.share_saved, r.copied));
        if (!r.conflicts.isEmpty()) {
            message(app.getString(R.string.share_conflicts, String.join(", ", r.conflicts)));
        }
        if (!r.failed.isEmpty()) {
            message(app.getString(R.string.share_save_failed, String.join(", ", r.failed)));
        }
    }

    /** Plugs the shared drive into the guest as a USB stick. Caller holds plugLock. */
    private void attachShare(QmpClient c) {
        if (shareAttached || !shareReady) return;
        File image = SharedFolder.image(vmDir);
        if (!image.isFile()) return;
        try {
            c.execute("blockdev-add", json("driver", "raw", "node-name", "share0",
                    "read-only", !vm.sharedWritable,
                    "file", json("driver", "file", "filename", image.getAbsolutePath())), 10000);
            try {
                c.execute("device_add", json("driver", "usb-storage", "drive", "share0",
                        "id", "sharedev", "removable", true, "bus", storageUsbBus), 10000);
            } catch (IOException e) {
                try {
                    c.execute("blockdev-del", json("node-name", "share0"), 5000);
                } catch (IOException ignored) {
                    // the node goes away with the process at the latest
                }
                throw e;
            }
            shareAttached = true;
        } catch (IOException e) {
            Log.w(TAG, "share attach failed", e);
            message(app.getString(R.string.share_failed, String.valueOf(e.getMessage())));
        }
    }

    /** Unplugs the shared drive, like pulling a USB stick. Caller holds plugLock. */
    private void detachShare(QmpClient c) {
        if (!shareAttached) return;
        shareAttached = false;
        try {
            unplug(c, "sharedev");
        } catch (IOException e) {
            Log.w(TAG, "share detach failed", e);
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            try {
                c.execute("blockdev-del", json("node-name", "share0"), 5000);
                return;
            } catch (IOException e) {
                SystemClock.sleep(300); // still referenced until the device is gone
            }
        }
    }

    /** True when this VM has a shared folder that can be synchronised. */
    public boolean hasShare() {
        return !vm.sharedUri.isEmpty() && vm.os != OsType.DOS;
    }

    /**
     * Brings both sides up to date without restarting the VM: the drive is unplugged, files
     * the guest changed are copied to the phone, the folder is read again, and the drive is
     * plugged back in. Blocks; call from a background thread.
     */
    public void syncShare() throws IOException {
        QmpClient c = qmpOrThrow();
        synchronized (plugLock) {
            detachShare(c);
            saveShare();
            prepareShare();
            attachShare(c);
            if (!shareAttached) throw new IOException(app.getString(R.string.share_sync_failed));
        }
    }

    // ------------------------------------------------------------------ disc drive

    /** Finds the CD drive in a {@code query-block} reply; throws if this VM cannot swap discs. */
    private JSONObject cdDrive(QmpClient c) throws IOException {
        JSONArray drives = c.execute("query-block").optJSONArray("return");
        for (int i = 0; drives != null && i < drives.length(); i++) {
            JSONObject d = drives.optJSONObject(i);
            if (d == null || !"cd0".equals(d.optString("device"))) continue;
            if (!d.optBoolean("removable", false) || d.optString("qdev", "").isEmpty()) break;
            return d;
        }
        throw new IOException(app.getString(R.string.cd_not_changeable));
    }

    /** Opens the tray and takes out whatever is in the drive. Caller holds plugLock. */
    private void removeDisc(QmpClient c, JSONObject drive) throws IOException {
        String qdev = drive.optString("qdev");
        // "force" opens the tray even if the guest has locked it, like the pinhole on a drive.
        c.execute("blockdev-open-tray", json("id", qdev, "force", true), 10000);
        if (drive.has("inserted")) {
            c.execute("blockdev-remove-medium", json("id", qdev), 10000);
        }
        if (cdNode != null) {
            try {
                c.execute("blockdev-del", json("node-name", cdNode), 5000);
            } catch (IOException e) {
                Log.w(TAG, "old disc node not removed", e);
            }
            removeFdset(c, cdFdset);
            cdNode = null;
        }
    }

    /** Takes the disc out of the drive. Blocks. */
    public void ejectDisc() throws IOException {
        QmpClient c = qmpOrThrow();
        synchronized (plugLock) {
            removeDisc(c, cdDrive(c));
        }
        vm.cdUri = "";
        vm.cdPath = "";
        vm.cdLabel = "";
        vm.bootCdFirst = false;
        store.save(vm);
    }

    /** Puts another disc image into the drive. Blocks. */
    public void insertDisc(Uri uri, String label) throws IOException {
        QmpClient c = qmpOrThrow();
        ParcelFileDescriptor pfd;
        try {
            pfd = app.getContentResolver().openFileDescriptor(uri, "r");
        } catch (Exception e) {
            throw new IOException(String.valueOf(e.getMessage()));
        }
        if (pfd == null) throw new IOException("cannot open the image");
        try {
            synchronized (plugLock) {
                JSONObject drive = cdDrive(c);
                removeDisc(c, drive);
                String qdev = drive.optString("qdev");
                int n = ++cdCounter;
                int fdset = 200 + n;
                String node = "disc" + n;
                c.execute("add-fd", json("fdset-id", fdset), 5000, pfd.getFileDescriptor());
                try {
                    c.execute("blockdev-add", json("driver", "raw", "node-name", node,
                            "read-only", true,
                            "file", json("driver", "file", "filename", "/dev/fdset/" + fdset,
                                    "locking", "off")), 10000);
                    try {
                        c.execute("blockdev-insert-medium", json("id", qdev, "node-name", node),
                                10000);
                    } catch (IOException e) {
                        c.execute("blockdev-del", json("node-name", node), 5000);
                        throw e;
                    }
                } catch (IOException e) {
                    removeFdset(c, fdset);
                    throw e;
                }
                cdNode = node;
                cdFdset = fdset;
                c.execute("blockdev-close-tray", json("id", qdev), 10000);
            }
        } finally {
            try {
                pfd.close();
            } catch (IOException ignored) {
                // QEMU holds its own copy
            }
        }
        // The next start uses the same disc, so a saved state finds what it expects.
        vm.cdUri = uri.toString();
        vm.cdPath = "";
        vm.cdLabel = label == null ? "" : label;
        vm.cdIsDiskImage = false;
        store.save(vm);
    }

    // ------------------------------------------------------------------ hot plug

    private static JSONObject json(Object... keyValues) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < keyValues.length; i += 2) {
                o.put((String) keyValues[i], keyValues[i + 1]);
            }
        } catch (JSONException e) {
            throw new IllegalArgumentException(e);
        }
        return o;
    }

    /** Removes a device and waits until QEMU reports that it is gone. */
    private void unplug(QmpClient c, String id) throws IOException {
        synchronized (deletedDevices) {
            deletedDevices.remove(id);
        }
        c.execute("device_del", json("id", id), 10000);
        long deadline = SystemClock.elapsedRealtime() + 5000;
        synchronized (deletedDevices) {
            while (!deletedDevices.remove(id)) {
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) return;
                try {
                    deletedDevices.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * Unplugs everything that was plugged in at run time. A saved state must only contain the
     * hardware from the command line, otherwise it cannot be loaded again.
     */
    private void detachPlugged(QmpClient c) {
        detachShare(c);
        for (UsbAttachment a : usb.values()) {
            if (a.plugged) unplugUsb(c, a);
        }
    }

    private void replug(QmpClient c) {
        attachShare(c);
        for (UsbAttachment a : usb.values()) {
            if (a.plugged) continue;
            try {
                plugUsb(c, a);
            } catch (IOException e) {
                message(app.getString(R.string.usb_attach_failed, String.valueOf(e.getMessage())));
            }
        }
    }

    // ------------------------------------------------------------------ USB devices

    /** Names (as in {@link UsbDevice#getDeviceName()}) of the devices given to the guest. */
    public Set<String> attachedUsb() {
        synchronized (plugLock) {
            return new HashSet<>(usb.keySet());
        }
    }

    /**
     * Gives an opened USB device to the guest. Blocks; call from a background thread. The
     * session takes ownership of {@code conn}.
     */
    public void attachUsb(UsbDevice device, UsbDeviceConnection conn) throws IOException {
        QmpClient c;
        try {
            c = qmpOrThrow();
        } catch (IOException e) {
            conn.close();
            throw e;
        }
        synchronized (plugLock) {
            if (usb.containsKey(device.getDeviceName())) {
                conn.close();
                return;
            }
            UsbAttachment a = new UsbAttachment(device, conn);
            try {
                plugUsb(c, a);
            } catch (IOException e) {
                conn.close();
                throw e;
            }
            usb.put(device.getDeviceName(), a);
        }
    }

    /** Takes a USB device away from the guest. Blocks. */
    public void detachUsb(String deviceName) {
        QmpClient c = qmp;
        synchronized (plugLock) {
            UsbAttachment a = usb.remove(deviceName);
            if (a == null) return;
            if (c != null && a.plugged) unplugUsb(c, a);
            a.conn.close();
        }
    }

    private void plugUsb(QmpClient c, UsbAttachment a) throws IOException {
        int n = ++usbCounter;
        a.fdset = 100 + n;
        a.qdev = "usbhost" + n;
        // QEMU cannot open /dev/bus/usb itself; it gets the descriptor Android opened for us.
        ParcelFileDescriptor dup = ParcelFileDescriptor.fromFd(a.conn.getFileDescriptor());
        try {
            c.execute("add-fd", json("fdset-id", a.fdset), 5000, dup.getFileDescriptor());
        } finally {
            dup.close();
        }
        List<String> buses = new ArrayList<>();
        buses.add(storageUsbBus);
        if (usbBus != null && !usbBus.equals(storageUsbBus)) buses.add(usbBus);
        IOException last = null;
        for (String bus : buses) {
            // On older machine types the fast bus only takes high-speed devices; the slow one
            // takes the rest.
            try {
                c.execute("device_add", json("driver", "usb-host",
                        "hostdevice", "/dev/fdset/" + a.fdset, "id", a.qdev, "bus", bus), 15000);
                a.plugged = true;
                return;
            } catch (IOException e) {
                last = e;
            }
        }
        removeFdset(c, a.fdset);
        throw last != null ? last : new IOException("no USB bus");
    }

    private void unplugUsb(QmpClient c, UsbAttachment a) {
        a.plugged = false;
        try {
            unplug(c, a.qdev);
        } catch (IOException e) {
            Log.w(TAG, "usb detach failed", e);
        }
        removeFdset(c, a.fdset);
    }

    private static void removeFdset(QmpClient c, int fdset) {
        try {
            c.execute("remove-fd", json("fdset-id", fdset), 5000);
        } catch (IOException ignored) {
            // QEMU drops the set by itself once nothing uses it
        }
    }

    /**
     * Stops the VM. With {@code allowSuspend} the VM state is saved first if configured; if that
     * fails the VM is not stopped but goes on running, because switching it off would lose
     * whatever is open in it. The reason is then available from {@link #takeSuspendError()}.
     */
    public void stop(boolean allowSuspend) {
        if (state == State.STOPPED || state == State.STOPPING) return;
        final QmpClient c = qmp;
        final int child = pid;
        final boolean suspend = allowSuspend && vm.suspendOnStop && c != null;
        // While the state is being saved nobody has asked QEMU to exit yet: if it dies then, that
        // is a crash and has to be reported as one.
        stopRequested = !suspend;
        setState(State.STOPPING);
        new Thread(() -> {
            if (suspend) {
                String error = suspend(c);
                if (error != null && !c.isClosed()) {
                    continueAfterFailedSuspend(c, error);
                    return;
                }
                // Without a control channel QEMU has died or can only be killed below; onExit
                // reports it as a failure.
                stopRequested = error == null;
            }
            if (c != null) {
                try {
                    c.execute("quit", null, 3000);
                } catch (IOException ignored) {
                    // the socket closes as QEMU exits
                }
            }
            long deadline = SystemClock.elapsedRealtime() + 5000;
            while (state != State.STOPPED && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100);
            }
            if (state != State.STOPPED && child > 0) NativeBridge.kill(child, 9);
        }, "vm-stop").start();
    }

    /** Saves the VM's state for the next start. Returns null on success, else what went wrong. */
    private String suspend(QmpClient c) {
        try {
            c.execute("stop");
            synchronized (plugLock) {
                detachPlugged(c);
            }
            String out = c.hmp("savevm " + VmConfig.SUSPEND_TAG, 15 * 60 * 1000L).trim();
            if (!out.isEmpty()) return out;
            vm.hasSuspendState = true;
            store.save(vm);
            return null;
        } catch (IOException e) {
            return String.valueOf(e.getMessage());
        }
    }

    /** Puts the VM back to work after its state could not be saved. */
    private void continueAfterFailedSuspend(QmpClient c, String error) {
        synchronized (plugLock) {
            replug(c);
        }
        if (pauseMask == 0) {
            try {
                c.execute("cont");
            } catch (IOException e) {
                Log.w(TAG, "cannot continue after a failed suspend", e);
                pauseMask |= PAUSE_USER; // "Resume" in the menu tries again
            }
        }
        setSuspendError(error);
        if (setStateIf(State.STOPPING, pauseMask != 0 ? State.PAUSED : State.RUNNING)) {
            startMonitor();
        }
    }

    // ------------------------------------------------------------------ control

    public void pause(int reason) {
        boolean was = pauseMask != 0;
        pauseMask |= reason;
        if (!was && state == State.RUNNING) {
            async(() -> {
                qmpOrThrow().execute("stop");
                setState(State.PAUSED);
            });
        }
    }

    public void resume(int reason) {
        if ((pauseMask & reason) == 0) return;
        pauseMask &= ~reason;
        if (pauseMask == 0 && state == State.PAUSED) {
            async(() -> {
                qmpOrThrow().execute("cont");
                setState(State.RUNNING);
            });
        }
    }

    public void setLink(boolean up) {
        async(() -> {
            JSONObject args = new JSONObject();
            try {
                args.put("name", "nic0");
                args.put("up", up);
            } catch (JSONException e) {
                throw new IOException(e);
            }
            qmpOrThrow().execute("set_link", args, 5000);
            linkUp = up;
            setState(state);
        });
    }

    public void powerButton() {
        async(() -> qmpOrThrow().execute("system_powerdown"));
    }

    public void reset() {
        async(() -> qmpOrThrow().execute("system_reset"));
    }

    // ------------------------------------------------------------------ snapshots

    /** The serial console of this VM, or null when it has none or is not running. */
    public SerialConsole serial() {
        return serial;
    }

    /** Lists the saved states of the running VM. Blocks. */
    public List<Snapshots.Info> snapshots() throws IOException {
        return Snapshots.fromQueryBlock(qmpOrThrow().execute("query-block"));
    }

    /**
     * Saves the VM's state under {@code tag}. Blocks, possibly for minutes. Returns QEMU's
     * complaint, or an empty string on success.
     */
    public String saveSnapshot(String tag) throws IOException {
        QmpClient c = qmpOrThrow();
        synchronized (plugLock) {
            detachPlugged(c);
            try {
                return c.hmp("savevm " + tag, 15 * 60 * 1000L).trim();
            } finally {
                replug(c);
            }
        }
    }

    /** Goes back to a saved state. Blocks. Returns QEMU's complaint, or "" on success. */
    public String loadSnapshot(String ref) throws IOException {
        QmpClient c = qmpOrThrow();
        synchronized (plugLock) {
            detachPlugged(c);
            try {
                return c.hmp("loadvm " + ref, 15 * 60 * 1000L).trim();
            } finally {
                replug(c);
            }
        }
    }

    /** Deletes a saved state. Blocks. Returns QEMU's complaint, or "" on success. */
    public String deleteSnapshot(String ref) throws IOException {
        return qmpOrThrow().hmp("delvm " + ref, 5 * 60 * 1000L).trim();
    }

    private interface QmpTask {
        void run() throws IOException;
    }

    private void async(QmpTask task) {
        new Thread(() -> {
            try {
                task.run();
            } catch (IOException e) {
                message(e.getMessage());
            }
        }, "vm-qmp").start();
    }

    private QmpClient qmpOrThrow() throws IOException {
        QmpClient c = qmp;
        if (c == null) throw new IOException(app.getString(R.string.err_not_running));
        return c;
    }

    @Override
    public void onQmpEvent(String name, JSONObject data) {
        Log.d(TAG, vm.name + " event " + name);
        if ("DEVICE_DELETED".equals(name) && data != null) {
            String device = data.optString("device", "");
            if (!device.isEmpty()) {
                synchronized (deletedDevices) {
                    deletedDevices.add(device);
                    deletedDevices.notifyAll();
                }
            }
        }
    }

    // ------------------------------------------------------------------ vCPU load and pinning

    private void monitorLoop() {
        int[] tids = null;
        long[] lastTicks = null;
        long lastTime = 0;
        int[] assigned = null;
        long tck = 100;
        try {
            tck = Os.sysconf(OsConstants._SC_CLK_TCK);
        } catch (Exception ignored) {
            // keep the Linux default
        }
        int tick = 0;
        while (monitor == Thread.currentThread()
                && (state == State.RUNNING || state == State.PAUSED)) {
            SystemClock.sleep(1000);
            int child = pid;
            QmpClient c = qmp;
            if (child <= 0 || c == null) break;
            try {
                if (tids == null) {
                    tids = queryVcpuThreads(c);
                    if (tids.length == 0) {
                        tids = null;
                        continue;
                    }
                    lastTicks = new long[tids.length];
                    for (int i = 0; i < tids.length; i++) lastTicks[i] = cpuTicks(child, tids[i]);
                    lastTime = SystemClock.elapsedRealtime();
                    assigned = new int[tids.length];
                    java.util.Arrays.fill(assigned, -1);
                    continue;
                }
                long now = SystemClock.elapsedRealtime();
                float dt = (now - lastTime) / 1000f;
                float[] load = new float[tids.length];
                for (int i = 0; i < tids.length; i++) {
                    long t = cpuTicks(child, tids[i]);
                    load[i] = dt > 0 ? Math.min(1f, (t - lastTicks[i]) / (float) tck / dt) : 0f;
                    lastTicks[i] = t;
                }
                lastTime = now;
                vcpuLoad = load;
                if ((tick++ % 2) == 0) rebalance(tids, load, assigned);
            } catch (Exception e) {
                Log.w(TAG, "monitor: " + e);
            }
        }
    }

    private static int[] queryVcpuThreads(QmpClient c) throws IOException {
        JSONArray arr = c.execute("query-cpus-fast").optJSONArray("return");
        if (arr == null) return new int[0];
        int[] tids = new int[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            int idx = o.optInt("cpu-index", i);
            if (idx >= 0 && idx < tids.length) tids[idx] = o.optInt("thread-id", 0);
        }
        return tids;
    }

    private static long cpuTicks(int pid, int tid) {
        try {
            String s = Io.readText(new File("/proc/" + pid + "/task/" + tid + "/stat"));
            String[] f = s.substring(s.lastIndexOf(')') + 2).split(" ");
            return Long.parseLong(f[11]) + Long.parseLong(f[12]); // utime + stime
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * Gives every vCPU thread its own host core. The busiest vCPUs get the fastest cores; the
     * Sustained profile leaves the hottest cores unused.
     */
    private void rebalance(int[] tids, float[] load, int[] assigned) {
        CpuTopology topo = CpuTopology.get();
        List<Integer> cores = new ArrayList<>();
        int skip = 0;
        if (VmConfig.PROFILE_SUSTAINED.equals(vm.profile)) {
            skip = (topo.performanceCores() + 1) / 2;
            if (topo.count - skip < tids.length) skip = Math.max(0, topo.count - tids.length);
        }
        for (int i = skip; i < topo.count; i++) cores.add(topo.byPerformance[i]);
        if (cores.size() < tids.length) {
            // More vCPUs than cores: let the scheduler float them.
            for (int i = 0; i < tids.length; i++) {
                if (assigned[i] != -2) {
                    NativeBridge.setAffinity(tids[i], topo.allMask());
                    assigned[i] = -2;
                }
            }
            return;
        }
        Integer[] order = new Integer[tids.length];
        for (int i = 0; i < order.length; i++) order[i] = i;
        // Hysteresis: a vCPU keeps its rank unless another one is clearly busier.
        java.util.Arrays.sort(order, (a, b) -> {
            float d = load[b] - load[a];
            if (Math.abs(d) < 0.15f) return Integer.compare(a, b);
            return d > 0 ? 1 : -1;
        });
        for (int rank = 0; rank < order.length; rank++) {
            int v = order[rank];
            int core = cores.get(rank);
            if (assigned[v] != core && tids[v] > 0) {
                if (NativeBridge.setAffinity(tids[v], 1L << core) == 0) assigned[v] = core;
            }
        }
    }
}
