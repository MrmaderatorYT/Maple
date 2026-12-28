package com.ccs.maple.ui;

import android.content.Context;
import android.text.format.DateUtils;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.qemu.VmSession;

/** How the state of a VM is worded and coloured in the list, its details and notifications. */
public final class VmTexts {
    private VmTexts() {
    }

    public static int state(VmSession.State st) {
        switch (st) {
            case STARTING:
                return R.string.state_starting;
            case RUNNING:
                return R.string.state_running;
            case PAUSED:
                return R.string.state_paused;
            case STOPPING:
                return R.string.state_stopping;
            default:
                return R.string.state_stopped;
        }
    }

    /** {@code live} is the VM's session if it is switched on, else null. */
    static int state(VmConfig vm, VmSession live) {
        if (live != null) return state(live.state());
        return vm.hasSuspendState ? R.string.state_suspended : R.string.state_stopped;
    }

    static int stateColor(VmConfig vm, VmSession live) {
        if (live == null) {
            return vm.hasSuspendState ? R.color.state_suspended : R.color.state_off;
        }
        return live.state() == VmSession.State.RUNNING ? R.color.state_on : R.color.state_paused;
    }

    /** "On for 2 h 5 min", "Last started: 19 December, 13:55" or "Never started". */
    static String usage(Context c, VmConfig vm, VmSession live) {
        if (live != null) return c.getString(R.string.vm_on_for, duration(c, live.uptimeMs()));
        if (vm.lastUsed <= 0) return c.getString(R.string.vm_never_started);
        return c.getString(R.string.vm_last_started, date(c, vm.lastUsed));
    }

    static String date(Context c, long time) {
        // The function below would say "0 minutes ago".
        if (Math.abs(System.currentTimeMillis() - time) < DateUtils.MINUTE_IN_MILLIS) {
            return DateUtils.formatDateTime(c, time, DateUtils.FORMAT_SHOW_TIME);
        }
        return DateUtils.getRelativeDateTimeString(c, time, DateUtils.MINUTE_IN_MILLIS,
                DateUtils.WEEK_IN_MILLIS, 0).toString();
    }

    static String duration(Context c, long ms) {
        long min = ms / 60000;
        if (min < 1) return c.getString(R.string.time_under_minute);
        if (min < 60) return c.getString(R.string.time_min, min);
        return c.getString(R.string.time_hours, min / 60, min % 60);
    }
}
