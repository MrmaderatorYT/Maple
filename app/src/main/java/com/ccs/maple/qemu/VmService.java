package com.ccs.maple.qemu;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.ui.VmActivity;
import com.ccs.maple.ui.VmTexts;
import com.ccs.maple.util.Sizes;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Foreground service that keeps running VMs alive while the app is in the background and
 * guards them: VMs pause when the phone overheats and resume once it has cooled down, and a
 * warning is posted when the battery runs low.
 */
public final class VmService extends Service {
    private static final String CHANNEL_RUN = "running";
    private static final String CHANNEL_ALERT = "alerts";
    private static final int NOTE_RUN_BASE = 1000;
    private static final int NOTE_BATTERY = 2;
    private static final int NOTE_HEAT = 3;

    // Buttons of a VM's notification. ACTION_KEEP is sent when the notification is swiped away.
    private static final String ACTION_KEEP = "com.ccs.maple.KEEP_NOTIFICATION";
    private static final String ACTION_PAUSE = "com.ccs.maple.PAUSE";
    private static final String ACTION_RESUME = "com.ccs.maple.RESUME";
    private static final String ACTION_POWER = "com.ccs.maple.POWER_BUTTON";
    private static final String ACTION_SUSPEND = "com.ccs.maple.SUSPEND";
    private static final String EXTRA_VM = "vm";

    private static final Map<String, VmSession> SESSIONS = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<Runnable> CHANGE_LISTENERS =
            new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile VmService instance;

    // ------------------------------------------------------------------ static registry

    public static VmSession get(String id) {
        return id == null ? null : SESSIONS.get(id);
    }

    public static Collection<VmSession> all() {
        return new ArrayList<>(SESSIONS.values());
    }

    public static boolean isRunning(String id) {
        VmSession s = get(id);
        return s != null && s.isAlive();
    }

    /** Returns the live session for this VM, starting it if needed. */
    public static VmSession start(Context context, VmConfig vm) {
        VmSession existing = SESSIONS.get(vm.id);
        if (existing != null && existing.isAlive()) return existing;
        VmSession s = new VmSession(context, vm);
        SESSIONS.put(vm.id, s);
        Context app = context.getApplicationContext();
        app.startForegroundService(new Intent(app, VmService.class));
        s.start();
        return s;
    }

    static void onSessionStopped(VmSession s) {
        // The stopped session stays readable (lastError) until the same VM is started again.
        notifyChanged();
    }

    public static void addChangeListener(Runnable r) {
        CHANGE_LISTENERS.addIfAbsent(r);
    }

    public static void removeChangeListener(Runnable r) {
        CHANGE_LISTENERS.remove(r);
    }

    public static void notifyChanged() {
        MAIN.post(() -> {
            for (Runnable r : CHANGE_LISTENERS) r.run();
            VmService svc = instance;
            if (svc != null) svc.refresh();
        });
    }

    private static List<VmSession> alive() {
        List<VmSession> out = new ArrayList<>();
        for (VmSession s : SESSIONS.values()) {
            if (s.isAlive()) out.add(s);
        }
        return out;
    }

    // ------------------------------------------------------------------ service

    private PowerManager power;
    private PowerManager.WakeLock wake;
    private boolean started;
    private int lastStartId;
    /** The VM whose notification belongs to the service; the others have ordinary ones. */
    private String foregroundVm;
    private final Map<String, Integer> noteIds = new HashMap<>();
    private final Set<String> shown = new HashSet<>();
    private final PowerManager.OnThermalStatusChangedListener thermalListener = this::onThermal;
    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_BATTERY_LOW.equals(intent.getAction()) && !alive().isEmpty()) {
                alert(NOTE_BATTERY, getString(R.string.note_battery_title),
                        getString(R.string.note_battery_text));
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_RUN,
                getString(R.string.channel_running), NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ALERT,
                getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH));
        power = getSystemService(PowerManager.class);
        wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Maple:vm");
        wake.setReferenceCounted(false);
        power.addThermalStatusListener(getMainExecutor(), thermalListener);
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_LOW));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        started = true;
        lastStartId = startId;
        if (intent != null && intent.getAction() != null) {
            onAction(intent.getAction(), get(intent.getStringExtra(EXTRA_VM)));
        }
        if (alive().isEmpty()) {
            // A VM that failed before the service came up must not leave a notification behind,
            // but the service has to go to the foreground once.
            foreground(NOTE_RUN_BASE, new Notification.Builder(this, CHANNEL_RUN)
                    .setSmallIcon(R.drawable.ic_stat_vm)
                    .setContentTitle(getString(R.string.channel_running)).build());
        }
        refresh();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        wake.release();
        power.removeThermalStatusListener(thermalListener);
        unregisterReceiver(batteryReceiver);
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // VMs keep running when the task is swiped away; the notification brings the UI back.
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void onAction(String action, VmSession s) {
        if (s == null || !s.isAlive()) return;
        switch (action) {
            case ACTION_PAUSE:
                s.pause(VmSession.PAUSE_USER);
                break;
            case ACTION_RESUME:
                s.resume(VmSession.PAUSE_USER);
                break;
            case ACTION_POWER:
                s.powerButton();
                break;
            case ACTION_SUSPEND:
                s.stop(true);
                break;
            default: // ACTION_KEEP: refresh() puts the notification back
                break;
        }
    }

    private void refresh() {
        if (!started) return;
        List<VmSession> live = alive();
        updateWakeLock(live);
        NotificationManager nm = getSystemService(NotificationManager.class);
        Set<String> now = new HashSet<>();
        for (VmSession s : live) now.add(s.vm.id);
        if (!now.contains(foregroundVm)) foregroundVm = live.isEmpty() ? null : live.get(0).vm.id;
        for (VmSession s : live) {
            int id = noteId(s.vm.id);
            if (s.vm.id.equals(foregroundVm)) foreground(id, buildNotification(s));
            else nm.notify(id, buildNotification(s));
        }
        for (String id : shown) {
            if (!now.contains(id)) nm.cancel(noteId(id));
        }
        shown.clear();
        shown.addAll(now);
        if (live.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            // With the id, a start that is still on its way is not thrown away.
            stopSelf(lastStartId);
        }
    }

    /** Without this lock the processor sleeps soon after the screen goes off, and VMs with it. */
    private void updateWakeLock(List<VmSession> live) {
        boolean need = false;
        for (VmSession s : live) {
            if (s.vm.keepAwake && s.state() != VmSession.State.PAUSED) need = true;
        }
        if (need && !wake.isHeld()) wake.acquire();
        else if (!need && wake.isHeld()) wake.release();
    }

    private void foreground(int id, Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(id, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(id, n);
        }
    }

    private int noteId(String vmId) {
        Integer id = noteIds.get(vmId);
        if (id == null) {
            id = NOTE_RUN_BASE + 1 + noteIds.size();
            noteIds.put(vmId, id);
        }
        return id;
    }

    private PendingIntent action(String action, VmSession s) {
        return PendingIntent.getService(this, noteId(s.vm.id),
                new Intent(this, VmService.class).setAction(action).putExtra(EXTRA_VM, s.vm.id),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static Notification.Action button(String label, PendingIntent intent) {
        return new Notification.Action.Builder((Icon) null, label, intent).build();
    }

    /**
     * The notification of a VM that is switched on. It stays until the VM is off: Android 14 and
     * newer let the user swipe away even ongoing notifications, so it is posted again then.
     */
    private Notification buildNotification(VmSession s) {
        VmSession.State state = s.state();
        long uptime = s.uptimeMs();
        Notification.Builder b = new Notification.Builder(this, CHANNEL_RUN)
                .setSmallIcon(R.drawable.ic_stat_vm)
                .setColor(getColor(R.color.accent))
                .setContentTitle(s.vm.name)
                .setContentText(getString(R.string.note_vm_text, getString(VmTexts.state(state)),
                        Sizes.format(this, (long) s.vm.ramMb << 20)))
                .setContentIntent(PendingIntent.getActivity(this, noteId(s.vm.id),
                        VmActivity.intent(this, s.vm.id)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .setDeleteIntent(action(ACTION_KEEP, s))
                .setCategory(Notification.CATEGORY_SERVICE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(uptime > 0)
                .setWhen(System.currentTimeMillis() - uptime)
                .setUsesChronometer(uptime > 0);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        if (state == VmSession.State.RUNNING) {
            b.addAction(button(getString(R.string.m_pause), action(ACTION_PAUSE, s)));
        } else if (state == VmSession.State.PAUSED
                && (s.pauseMask() & VmSession.PAUSE_USER) != 0) {
            b.addAction(button(getString(R.string.m_resume), action(ACTION_RESUME, s)));
        }
        // Neither button can lose work: one saves the state, the other asks the guest to shut
        // down by itself (which a paused guest cannot do).
        if (s.vm.suspendOnStop) {
            if (state == VmSession.State.RUNNING || state == VmSession.State.PAUSED) {
                b.addAction(button(getString(R.string.m_suspend), action(ACTION_SUSPEND, s)));
            }
        } else if (state == VmSession.State.RUNNING) {
            b.addAction(button(getString(R.string.note_power), action(ACTION_POWER, s)));
        }
        return b.build();
    }

    private void alert(int id, String title, String text) {
        Notification n = new Notification.Builder(this, CHANNEL_ALERT)
                .setSmallIcon(R.drawable.ic_stat_vm)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .build();
        getSystemService(NotificationManager.class).notify(id, n);
    }

    private void onThermal(int status) {
        boolean pausedAny = false;
        for (VmSession s : alive()) {
            boolean sustained = VmConfig.PROFILE_SUSTAINED.equals(s.vm.profile);
            int limit = sustained ? PowerManager.THERMAL_STATUS_MODERATE
                    : PowerManager.THERMAL_STATUS_SEVERE;
            if (status >= limit) {
                if ((s.pauseMask() & VmSession.PAUSE_THERMAL) == 0) {
                    s.pause(VmSession.PAUSE_THERMAL);
                    pausedAny = true;
                }
            } else if (status <= limit - 2) {
                s.resume(VmSession.PAUSE_THERMAL);
            }
        }
        if (pausedAny) {
            alert(NOTE_HEAT, getString(R.string.note_heat_title),
                    getString(R.string.note_heat_text));
        } else if (status <= PowerManager.THERMAL_STATUS_LIGHT) {
            getSystemService(NotificationManager.class).cancel(NOTE_HEAT);
        }
    }
}
