package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.Snapshots;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.qemu.VmSession;
import com.ccs.maple.util.Io;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Saved states of one VM: take a snapshot, go back to one, delete one. Works on a running VM
 * through QEMU and on a stopped VM directly on its disk image.
 */
public final class SnapshotsActivity extends Activity {
    private static final String EXTRA_ID = "vm";

    public static Intent intent(Context c, String vmId) {
        return new Intent(c, SnapshotsActivity.class).putExtra(EXTRA_ID, vmId);
    }

    private interface Job {
        /** Returns an error message, or null/empty on success. */
        String run() throws Exception;
    }

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Snapshots.Info> items = new ArrayList<>();
    private ArrayAdapter<Snapshots.Info> adapter;
    private VmStore store;
    private VmConfig vm;
    private TextView empty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new VmStore(this);
        vm = store.get(getIntent().getStringExtra(EXTRA_ID));
        if (vm == null) {
            finish();
            return;
        }
        setTitle(getString(R.string.snap_title, vm.name));

        FrameLayout root = new FrameLayout(this);
        ListView list = new ListView(this);
        empty = new TextView(this);
        empty.setGravity(Gravity.CENTER);
        empty.setTextSize(16);
        int pad = (int) (32 * getResources().getDisplayMetrics().density);
        empty.setPadding(pad, pad, pad, pad);
        root.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        list.setEmptyView(empty);
        setContentView(root);
        Insets.fit(root);

        adapter = new ArrayAdapter<Snapshots.Info>(this, android.R.layout.simple_list_item_2,
                android.R.id.text1, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                Snapshots.Info s = items.get(position);
                ((TextView) v.findViewById(android.R.id.text1)).setText(s.name);
                ((TextView) v.findViewById(android.R.id.text2)).setText(describe(s));
                return v;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> showActions(items.get(pos)));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private VmSession liveSession() {
        VmSession s = VmService.get(vm.id);
        return s != null && s.isAlive() ? s : null;
    }

    private String describe(Snapshots.Info s) {
        String when = DateFormat.getMediumDateFormat(this).format(new Date(s.dateSec * 1000))
                + " " + DateFormat.getTimeFormat(this).format(new Date(s.dateSec * 1000));
        return when + " · " + Io.humanSize(s.stateSize);
    }

    private void refresh() {
        final VmSession live = liveSession();
        final File disk = Snapshots.internalDisk(vm, store.dir(vm));
        if (live == null && disk == null) {
            items.clear();
            adapter.notifyDataSetChanged();
            empty.setText(R.string.snap_need_running);
            return;
        }
        empty.setText(R.string.snap_loading);
        worker.execute(() -> {
            List<Snapshots.Info> result = new ArrayList<>();
            String error = null;
            try {
                result = live != null ? live.snapshots() : Snapshots.listOffline(this, disk);
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            final List<Snapshots.Info> r = result;
            final String err = error;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                items.clear();
                items.addAll(r);
                adapter.notifyDataSetChanged();
                empty.setText(err != null ? err : getString(live != null
                        ? R.string.snap_empty_running : R.string.snap_empty_stopped));
            });
        });
    }

    @SuppressWarnings("deprecation")
    private void run(int message, Job job, Runnable onSuccess) {
        ProgressDialog pd = ProgressDialog.show(this, null, getString(message), true, false);
        worker.execute(() -> {
            String error;
            try {
                error = job.run();
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            final String err = error;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                pd.dismiss();
                if (err != null && !err.isEmpty()) {
                    new AlertDialog.Builder(this).setTitle(R.string.snap_failed).setMessage(err)
                            .setPositiveButton(android.R.string.ok, null).show();
                } else if (onSuccess != null) {
                    onSuccess.run();
                }
                refresh();
            });
        });
    }

    // ------------------------------------------------------------------ actions

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, R.string.snap_new).setShowAsAction(
                MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) {
            askName();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void askName() {
        if (liveSession() == null) {
            Toast.makeText(this, R.string.snap_new_needs_running, Toast.LENGTH_LONG).show();
            return;
        }
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setText(new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(new Date()));
        input.selectAll();
        FrameLayout wrap = new FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);
        new AlertDialog.Builder(this)
                .setTitle(R.string.snap_new)
                .setMessage(R.string.snap_new_hint)
                .setView(wrap)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String tag = Snapshots.sanitizeTag(input.getText().toString());
                    if (tag.isEmpty()) {
                        Toast.makeText(this, R.string.snap_bad_name, Toast.LENGTH_LONG).show();
                        return;
                    }
                    VmSession live = liveSession();
                    if (live == null) return;
                    run(R.string.msg_saving_state, () -> live.saveSnapshot(tag),
                            () -> Toast.makeText(this, R.string.msg_state_saved,
                                    Toast.LENGTH_SHORT).show());
                })
                .show();
    }

    private void showActions(Snapshots.Info snap) {
        new AlertDialog.Builder(this)
                .setTitle(snap.name)
                .setItems(new CharSequence[]{getString(R.string.snap_restore),
                        getString(R.string.action_delete)}, (d, which) -> {
                    if (which == 0) confirmRestore(snap);
                    else confirmDelete(snap);
                })
                .show();
    }

    private void confirmRestore(Snapshots.Info snap) {
        new AlertDialog.Builder(this)
                .setTitle(snap.name)
                .setMessage(R.string.snap_restore_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.snap_restore, (d, w) -> restore(snap))
                .show();
    }

    private void restore(Snapshots.Info snap) {
        VmSession live = liveSession();
        if (live != null) {
            run(R.string.snap_restoring, () -> live.loadSnapshot(snap.ref()), () -> {
                Toast.makeText(this, R.string.msg_state_loaded, Toast.LENGTH_SHORT).show();
                finish();
            });
            return;
        }
        // A stopped VM boots straight into the snapshot.
        vm.bootSnapshot = snap.ref();
        vm.hasSuspendState = false;
        store.save(vm);
        startActivity(VmActivity.intent(this, vm.id));
        finish();
    }

    private void confirmDelete(Snapshots.Info snap) {
        new AlertDialog.Builder(this)
                .setTitle(snap.name)
                .setMessage(R.string.snap_delete_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> {
                    VmSession live = liveSession();
                    File disk = Snapshots.internalDisk(vm, store.dir(vm));
                    run(R.string.snap_deleting, () -> {
                        if (live != null) return live.deleteSnapshot(snap.ref());
                        if (disk == null) return getString(R.string.snap_need_running);
                        Snapshots.deleteOffline(this, store.dir(vm), disk, snap);
                        return null;
                    }, null);
                })
                .show();
    }
}
