package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;

import com.ccs.maple.R;
import com.ccs.maple.qemu.VmSession;

/** Tells the user that a VM is still running because its state could not be saved. */
final class SuspendErrorDialog {
    private SuspendErrorDialog() {
    }

    /** Shows the dialog if {@code session} has a failure that no screen has reported yet. */
    static void showIfAny(Activity activity, VmSession session) {
        if (!session.isAlive()) return;
        String error = session.takeSuspendError();
        if (error == null) return;
        new AlertDialog.Builder(activity)
                .setTitle(session.vm.name)
                .setMessage(activity.getString(R.string.suspend_failed, error))
                .setPositiveButton(R.string.suspend_failed_keep, null)
                .setNegativeButton(R.string.m_stop_no_save, (d, w) -> session.stop(false))
                .show();
    }
}
