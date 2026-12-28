package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.work.Job;

/** Tells the user how a background job ended, on whichever screen is open. */
final class JobMessages {
    private JobMessages() {
    }

    static boolean show(Activity a, Job job) {
        if (a.isFinishing() || a.isDestroyed()) return false;
        if (job.state() == Job.State.DONE) {
            Toast.makeText(a, job.doneText, Toast.LENGTH_LONG).show();
        } else {
            new AlertDialog.Builder(a).setTitle(job.title).setMessage(job.error())
                    .setPositiveButton(android.R.string.ok, null).show();
        }
        return true;
    }
}
