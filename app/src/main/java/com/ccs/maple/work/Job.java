package com.ccs.maple.work;

/** One long task (a download, a copy of a VM) that goes on while the app is in the background. */
public final class Job {
    public enum State {RUNNING, DONE, FAILED, CANCELLED}

    public interface Body {
        /** Runs on a thread of its own. Should stop with any exception once cancelled. */
        void run(Job job) throws Exception;
    }

    public final int id;
    public final String title;
    /** The VM whose files are in use and which must not be started or changed, or null. */
    public final String vmId;
    /** Said to the user when the job is done. */
    public final String doneText;

    volatile State state = State.RUNNING;
    private volatile String error;
    private volatile String phase;
    private volatile long done;
    private volatile long total;
    private volatile boolean cancel;
    private volatile String cancelReason;

    Job(int id, String title, String vmId, String doneText) {
        this.id = id;
        this.title = title;
        this.vmId = vmId;
        this.doneText = doneText;
    }

    public State state() {
        return state;
    }

    public String error() {
        return error;
    }

    /** What is going on, or null while there is nothing to say but the progress. */
    public String phase() {
        return phase;
    }

    public long done() {
        return done;
    }

    /** 0 or less when not known. */
    public long total() {
        return total;
    }

    /** Progress in percent, or -1 when not known. */
    public int percent() {
        long t = total;
        return t > 0 ? (int) Math.max(0, Math.min(100, done * 100 / t)) : -1;
    }

    public boolean cancelled() {
        return cancel;
    }

    /** Reports progress in bytes. May be called as often as is convenient. */
    public void progress(String phase, long done, long total) {
        this.phase = phase;
        this.done = done;
        this.total = total;
        Jobs.progressed();
    }

    /** {@code reason}: why the app itself gave up, or null if the user cancelled. */
    void cancel(String reason) {
        cancelReason = reason;
        cancel = true;
    }

    void finish(Throwable failure) {
        if (failure == null) {
            state = State.DONE;
        } else if (cancel && cancelReason == null) {
            state = State.CANCELLED;
        } else {
            error = cancelReason != null ? cancelReason
                    : failure.getMessage() != null ? failure.getMessage() : failure.toString();
            state = State.FAILED;
        }
    }
}
