package com.ccs.maple.work;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import com.ccs.maple.R;
import com.ccs.maple.ui.MainActivity;
import com.ccs.maple.util.Sizes;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Foreground service that keeps {@link Jobs} going and shows their progress. */
public final class WorkService extends Service {
    private static final String TAG = "MapleWork";
    private static final String CHANNEL = "work";
    private static final String CHANNEL_DONE = "work_done";
    private static final String ACTION_CANCEL = "com.ccs.maple.CANCEL_JOB";
    private static final String EXTRA_JOB = "job";
    private static final int NOTE_BASE = 2000;
    private static final int NOTE_RESULT_BASE = 3000;
    private static final long WAKE_LIMIT_MS = 6 * 60 * 60 * 1000L;

    private static WorkService instance;

    private PowerManager.WakeLock wake;
    /** The job whose notification belongs to the service; the others have ordinary ones. */
    private int foregroundJob;
    private boolean started;
    /** Android has ended the background work; until the next start nothing may be shown. */
    private boolean ended;
    private int lastStartId;
    private final Set<Integer> shown = new HashSet<>();

    static void refreshIfRunning() {
        if (instance != null) instance.refresh();
    }

    private static void createChannels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,
                c.getString(R.string.channel_work), NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_DONE,
                c.getString(R.string.channel_work_done), NotificationManager.IMPORTANCE_DEFAULT));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        createChannels(this);
        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "Maple:work");
        wake.setReferenceCounted(false);
        wake.acquire(WAKE_LIMIT_MS);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            Jobs.cancel(intent.getIntExtra(EXTRA_JOB, 0));
        }
        started = true;
        ended = false;
        lastStartId = startId;
        if (Jobs.active().isEmpty()) {
            // Finished before the service came up; it still has to go to the foreground once.
            toForeground(NOTE_BASE, builder(this, CHANNEL)
                    .setContentTitle(getString(R.string.channel_work)).build());
        }
        refresh();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        instance = null;
        wake.release();
        super.onDestroy();
    }

    /** Android 15 and newer give background transfers six hours a day. */
    @Override
    public void onTimeout(int startId, int fgsType) {
        end();
    }

    private void toForeground(int id, Notification note) {
        try {
            startForeground(id, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (IllegalStateException e) {
            // Not allowed now, usually because today's hours are used up.
            Log.w(TAG, "no foreground service", e);
            end();
        }
    }

    /**
     * Gives up all jobs. They need a moment to notice, but the service must stop at once and
     * must not go to the foreground again for them: Android would close the app, and every
     * running VM with it.
     */
    private void end() {
        ended = true;
        Jobs.cancelAll(getString(R.string.work_timeout));
        NotificationManager nm = getSystemService(NotificationManager.class);
        for (Job j : Jobs.active()) nm.cancel(NOTE_BASE + j.id);
        shown.clear();
        stopForeground(STOP_FOREGROUND_REMOVE);
        // With the id, a start that is still on its way is not thrown away.
        stopSelf(lastStartId);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void refresh() {
        if (!started || ended) return;
        List<Job> jobs = Jobs.active();
        NotificationManager nm = getSystemService(NotificationManager.class);
        Set<Integer> now = new HashSet<>();
        boolean keep = false;
        for (Job j : jobs) {
            now.add(j.id);
            if (j.id == foregroundJob) keep = true;
        }
        if (!keep && !jobs.isEmpty()) foregroundJob = jobs.get(0).id;
        for (Job j : jobs) {
            if (j.id == foregroundJob) {
                toForeground(NOTE_BASE + j.id, build(j));
                if (ended) return;
            } else {
                nm.notify(NOTE_BASE + j.id, build(j));
            }
        }
        for (int id : shown) {
            if (!now.contains(id)) nm.cancel(NOTE_BASE + id);
        }
        shown.clear();
        shown.addAll(now);
        if (jobs.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            // With the id, a start that is still on its way is not thrown away.
            stopSelf(lastStartId);
        }
    }

    private static Notification.Builder builder(Context c, String channel) {
        return new Notification.Builder(c, channel)
                .setSmallIcon(R.drawable.ic_stat_vm)
                .setContentIntent(PendingIntent.getActivity(c, 0,
                        new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
    }

    private Notification build(Job j) {
        PendingIntent cancel = PendingIntent.getService(this, j.id,
                new Intent(this, WorkService.class).setAction(ACTION_CANCEL)
                        .putExtra(EXTRA_JOB, j.id),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int percent = j.percent();
        return builder(this, CHANNEL)
                .setContentTitle(j.title)
                .setContentText(j.cancelled() ? getString(R.string.work_cancelling)
                        : describe(this, j))
                .setProgress(100, Math.max(0, percent), percent < 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder((Icon) null,
                        getString(android.R.string.cancel), cancel).build())
                .build();
    }

    /** "Checking… 120 MB of 1.2 GB", as far as these are known. */
    public static String describe(Context c, Job j) {
        StringBuilder sb = new StringBuilder();
        if (j.phase() != null) sb.append(j.phase());
        if (j.done() > 0 || j.total() > 0) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(j.total() > 0 ? c.getString(R.string.work_progress, Sizes.format(c, j.done()),
                    Sizes.format(c, j.total())) : Sizes.format(c, j.done()));
        }
        return sb.toString();
    }

    /** Tells the user how a job ended when no screen of the app is there to do it. */
    static void postResult(Context c, Job j) {
        createChannels(c);
        String text = j.state() == Job.State.DONE ? j.doneText
                : c.getString(R.string.lib_failed, j.error());
        c.getSystemService(NotificationManager.class).notify(NOTE_RESULT_BASE + j.id,
                builder(c, CHANNEL_DONE)
                        .setContentTitle(j.title)
                        .setContentText(text)
                        .setStyle(new Notification.BigTextStyle().bigText(text))
                        .setAutoCancel(true)
                        .build());
    }
}
