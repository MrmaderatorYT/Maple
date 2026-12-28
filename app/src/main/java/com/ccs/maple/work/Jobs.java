package com.ccs.maple.work;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Runs long tasks. While there are any, {@link WorkService} keeps the app alive and shows them in
 * the notification panel. Jobs are started, and finish, on the main thread.
 */
public final class Jobs {
    private static final String TAG = "MapleWork";
    private static final long PROGRESS_EVERY_MS = 400;

    public interface Listener {
        /** A job started, finished or made progress. */
        void onJobsChanged();

        /** Returns true if the user has now been told how the job ended. */
        boolean onJobFinished(Job job);
    }

    private static final List<Job> ACTIVE = new CopyOnWriteArrayList<>();
    private static final List<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int lastId;
    private static volatile long lastProgress;

    private Jobs() {
    }

    public static Job start(Context context, String title, String vmId, String doneText,
                            Job.Body body) {
        Context app = context.getApplicationContext();
        Job job = new Job(++lastId, title, vmId, doneText);
        ACTIVE.add(job);
        app.startForegroundService(new Intent(app, WorkService.class));
        new Thread(() -> {
            Throwable failure = null;
            try {
                body.run(job);
            } catch (Throwable t) { // also an OutOfMemoryError must release the VM
                failure = t;
                if (!job.cancelled()) Log.w(TAG, title + " failed", t);
            }
            final Throwable f = failure;
            MAIN.post(() -> finished(app, job, f));
        }, "job-" + job.id).start();
        changed();
        return job;
    }

    private static void finished(Context app, Job job, Throwable failure) {
        job.finish(failure);
        ACTIVE.remove(job);
        changed();
        if (job.state() == Job.State.CANCELLED) return;
        for (Listener l : LISTENERS) {
            if (l.onJobFinished(job)) return;
        }
        WorkService.postResult(app, job);
    }

    /** Jobs that have not finished, oldest first. */
    public static List<Job> active() {
        return new ArrayList<>(ACTIVE);
    }

    /** The job that is using this VM's files, or null. */
    public static Job forVm(String vmId) {
        for (Job j : ACTIVE) {
            if (vmId != null && vmId.equals(j.vmId)) return j;
        }
        return null;
    }

    public static void cancel(Job job) {
        job.cancel(null);
    }

    static void cancel(int id) {
        for (Job j : ACTIVE) {
            if (j.id == id) j.cancel(null);
        }
    }

    static void cancelAll(String reason) {
        for (Job j : ACTIVE) j.cancel(reason);
    }

    public static void addListener(Listener l) {
        if (!LISTENERS.contains(l)) LISTENERS.add(l);
    }

    public static void removeListener(Listener l) {
        LISTENERS.remove(l);
    }

    static void progressed() {
        long now = System.currentTimeMillis();
        if (Math.abs(now - lastProgress) < PROGRESS_EVERY_MS) return;
        lastProgress = now;
        MAIN.post(Jobs::changed);
    }

    private static void changed() {
        for (Listener l : LISTENERS) l.onJobsChanged();
        WorkService.refreshIfRunning();
    }
}
