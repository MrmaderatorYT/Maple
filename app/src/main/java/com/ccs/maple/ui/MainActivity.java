package com.ccs.maple.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.QemuAssets;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.qemu.VmSession;
import com.ccs.maple.util.DiskInfo;
import com.ccs.maple.util.SharedFolder;
import com.ccs.maple.util.Sizes;
import com.ccs.maple.util.UtmImporter;
import com.ccs.maple.util.VmArchive;
import com.ccs.maple.util.VmCloner;
import com.ccs.maple.work.Job;
import com.ccs.maple.work.Jobs;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/** The list of virtual machines. */
public final class MainActivity extends Activity implements Jobs.Listener {
    private static final int REQ_UTM = 10;
    private static final int REQ_EXPORT = 11;
    private static final int REQ_IMPORT = 12;

    /** The VM waiting for the user to choose where its archive goes. */
    private String exportVmId;
    private static final String KEEP_EXPORT = "export";
    private static final long REFRESH_MS = 30000;
    private static boolean leftoversChecked;

    private VmStore store;
    private VmListAdapter adapter;
    private TextView banner;
    private final Runnable onChange = this::reload;
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** Keeps "on for 5 min" and the size of the disks current. */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            reload();
            ui.postDelayed(this, REFRESH_MS);
        }
    };
    private boolean resumed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new VmStore(this);
        if (savedInstanceState != null) exportVmId = savedInstanceState.getString(KEEP_EXPORT);

        removeLeftovers();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (32 * density);
        int gap = (int) (12 * density);
        banner = new TextView(this);
        banner.setTextSize(14);
        banner.setTextColor(getColor(R.color.state_on));
        banner.setPadding((int) (18 * density), gap, (int) (18 * density), gap / 2);
        root.addView(banner);
        FrameLayout content = new FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(null);
        list.setDrawSelectorOnTop(true);
        list.setPadding(0, gap / 2, 0, gap);
        list.setClipToPadding(false);
        TextView empty = new TextView(this);
        empty.setText(R.string.empty_list);
        empty.setGravity(Gravity.CENTER);
        empty.setTextSize(16);
        empty.setPadding(pad, pad, pad, pad);
        content.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        list.setEmptyView(empty);
        root.addView(content, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1f));
        setContentView(root);
        Insets.fit(root);

        adapter = new VmListAdapter(this, store, this::showItemMenu);
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> open(adapter.getItem(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            showItemMenu(v, adapter.getItem(pos));
            return true;
        });

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        // This screen may be recreated while the user is choosing the file.
        out.putString(KEEP_EXPORT, exportVmId);
    }

    /** Deletes what is left of copies that were cut short because the app was killed. */
    private void removeLeftovers() {
        if (leftoversChecked) return;
        leftoversChecked = true;
        // Looked up here, before any new copy can have been started in this process.
        List<String> ids = store.incomplete();
        if (ids.isEmpty()) return;
        new Thread(() -> {
            for (String id : ids) store.delete(id);
        }, "vm-leftovers").start();
    }

    @Override
    protected void onDestroy() {
        adapter.close();
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        VmService.addChangeListener(onChange);
        Jobs.addListener(this);
        tick.run();
        releaseFolders();
    }

    /** Gives back access to shared folders of VMs that are gone or use another folder now. */
    private void releaseFolders() {
        // The editor may hold a folder that has been picked but not saved yet.
        if (!EditVmActivity.isOpen()) SharedFolder.releaseUnused(this, store);
    }

    @Override
    protected void onPause() {
        resumed = false;
        ui.removeCallbacks(tick);
        Jobs.removeListener(this);
        VmService.removeChangeListener(onChange);
        super.onPause();
    }

    private void reload() {
        if (isDestroyed()) return;
        adapter.setVms(store.list());
        int on = 0;
        for (VmSession s : VmService.all()) {
            if (s.isAlive()) on++;
        }
        banner.setVisibility(on > 0 ? View.VISIBLE : View.GONE);
        if (on > 0) banner.setText(getResources().getQuantityString(R.plurals.vms_on, on, on));
        // A VM stopped from this list goes on running if its state could not be saved.
        if (resumed) {
            for (VmSession s : VmService.all()) SuspendErrorDialog.showIfAny(this, s);
        }
    }

    @Override
    public void onJobsChanged() {
        adapter.notifyDataSetChanged();
    }

    @Override
    public boolean onJobFinished(Job job) {
        reload();
        return JobMessages.show(this, job);
    }

    private void open(VmConfig vm) {
        Job job = Jobs.forVm(vm.id);
        if (job != null) {
            showBusy(vm, job);
            return;
        }
        if (!QemuAssets.binariesPresent(this)) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.err_no_qemu_title)
                    .setMessage(R.string.err_no_qemu_text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        if (!vm.hasDisk() && !vm.hasCd()) {
            Toast.makeText(this, R.string.err_nothing_to_boot, Toast.LENGTH_LONG).show();
            edit(vm);
            return;
        }
        startActivity(VmActivity.intent(this, vm.id));
    }

    private void edit(VmConfig vm) {
        startActivity(new Intent(this, EditVmActivity.class).putExtra(EditVmActivity.EXTRA_ID,
                vm.id));
    }

    /** While a VM is being copied, all that can be done with it is to stop the copying. */
    private void showBusy(VmConfig vm, Job job) {
        new AlertDialog.Builder(this)
                .setTitle(vm.name)
                .setMessage(getString(R.string.vm_job_running, job.title))
                .setPositiveButton(R.string.action_wait, null)
                .setNegativeButton(R.string.action_cancel_job, (d, w) -> Jobs.cancel(job))
                .show();
    }

    private void showItemMenu(View anchor, VmConfig vm) {
        Job job = Jobs.forVm(vm.id);
        if (job != null) {
            showBusy(vm, job);
            return;
        }
        boolean running = VmService.isRunning(vm.id);
        PopupMenu pm = new PopupMenu(this, anchor, Gravity.END);
        Menu m = pm.getMenu();
        m.add(0, 1, 0, running ? R.string.action_open : R.string.action_start);
        m.add(0, 10, 0, R.string.action_details);
        if (running) {
            m.add(0, 2, 0, R.string.action_stop);
        } else {
            m.add(0, 3, 0, R.string.action_edit);
            if (vm.hasSuspendState) m.add(0, 6, 0, R.string.action_discard_state);
        }
        m.add(0, 7, 0, R.string.m_snapshots);
        m.add(0, 9, 0, R.string.m_log);
        m.add(0, 4, 0, R.string.action_shortcut);
        if (!running) {
            if (vm.hasInternalDisk()) m.add(0, 11, 0, R.string.action_grow_disk);
            m.add(0, 12, 0, R.string.action_clone);
            m.add(0, 8, 0, R.string.action_export);
            m.add(0, 5, 0, R.string.action_delete);
        }
        pm.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    open(vm);
                    break;
                case 2: {
                    VmSession s = VmService.get(vm.id);
                    if (s != null) s.stop(true);
                    break;
                }
                case 3:
                    edit(vm);
                    break;
                case 4:
                    pinShortcut(vm);
                    break;
                case 5:
                    new AlertDialog.Builder(this)
                            .setTitle(vm.name)
                            .setMessage(R.string.confirm_delete)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.action_delete, (d, w) -> {
                                store.delete(vm.id);
                                releaseFolders();
                                reload();
                            })
                            .show();
                    break;
                case 6:
                    vm.hasSuspendState = false;
                    store.save(vm);
                    reload();
                    break;
                case 7:
                    startActivity(SnapshotsActivity.intent(this, vm.id));
                    break;
                case 9:
                    startActivity(LogActivity.intent(this, vm.id));
                    break;
                case 10:
                    VmDetails.show(this, store, vm);
                    break;
                case 11:
                    askDiskGrowth(vm);
                    break;
                case 12:
                    confirmClone(vm);
                    break;
                case 8:
                    exportVmId = vm.id;
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/octet-stream")
                            .putExtra(Intent.EXTRA_TITLE, VmArchive.safeTitle(vm.name) + "."
                                    + VmArchive.EXTENSION), REQ_EXPORT);
                    break;
                default:
                    break;
            }
            return true;
        });
        pm.show();
    }

    private void pinShortcut(VmConfig vm) {
        ShortcutManager sm = getSystemService(ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            Toast.makeText(this, R.string.err_shortcut, Toast.LENGTH_LONG).show();
            return;
        }
        ShortcutInfo info = new ShortcutInfo.Builder(this, "vm-" + vm.id)
                .setShortLabel(vm.name.isEmpty() ? getString(R.string.app_name) : vm.name)
                .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(VmActivity.intent(this, vm.id).setAction(Intent.ACTION_VIEW))
                .build();
        sm.requestPinShortcut(info, null);
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, R.string.action_new_vm).setShowAsAction(
                MenuItem.SHOW_AS_ACTION_IF_ROOM | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        menu.add(0, 2, 0, R.string.action_library).setShowAsAction(
                MenuItem.SHOW_AS_ACTION_IF_ROOM | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        menu.add(0, 5, 0, R.string.action_import_vm);
        menu.add(0, 3, 0, R.string.action_import_utm);
        menu.add(0, 4, 0, R.string.action_about);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        switch (item.getItemId()) {
            case 1:
                startActivity(new Intent(this, EditVmActivity.class));
                return true;
            case 2:
                startActivity(new Intent(this, LibraryActivity.class));
                return true;
            case 3:
                new AlertDialog.Builder(this)
                        .setTitle(R.string.action_import_utm)
                        .setMessage(R.string.utm_hint)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.action_choose, (d, w) -> startActivityForResult(
                                new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_UTM))
                        .show();
                return true;
            case 5:
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT);
                return true;
            case 4:
                new AlertDialog.Builder(this)
                        .setTitle(R.string.app_name)
                        .setMessage(R.string.about_text)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
                return true;
            default:
                return super.onOptionsItemSelected(item);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQ_UTM) {
            importUtm(data.getData());
        } else if (requestCode == REQ_EXPORT) {
            exportVm(data.getData());
        } else if (requestCode == REQ_IMPORT) {
            importVm(data.getData());
        }
    }

    // ------------------------------------------------------------------ copies and disks

    /** Reports a job's progress in the form the copying code expects. */
    private static VmArchive.Progress progress(Job job) {
        return new VmArchive.Progress() {
            @Override
            public void onProgress(long done, long total) {
                job.progress(null, done, total);
            }

            @Override
            public boolean cancelled() {
                return job.cancelled();
            }
        };
    }

    /**
     * True if nothing else uses the VM's files. Checked again when a dialog or a file picker has
     * been answered, because the VM may have been started meanwhile.
     */
    private boolean idle(VmConfig vm) {
        if (vm != null && !VmService.isRunning(vm.id) && Jobs.forVm(vm.id) == null) return true;
        Toast.makeText(this, R.string.err_vm_busy, Toast.LENGTH_LONG).show();
        return false;
    }

    private void exportVm(Uri target) {
        VmConfig vm = store.get(exportVmId);
        exportVmId = null;
        if (!idle(vm)) return;
        Context app = getApplicationContext();
        Jobs.start(this, getString(R.string.job_export, vm.name), vm.id,
                getString(R.string.export_done), job -> {
                    boolean ok = false;
                    try (OutputStream out = app.getContentResolver().openOutputStream(target,
                            "wt")) {
                        if (out == null) throw new IOException("cannot write the file");
                        VmArchive.exportVm(app, new VmStore(app), vm, out, progress(job));
                        ok = true;
                    } finally {
                        // Do not leave half an archive behind.
                        if (!ok) deleteDocument(app, target);
                    }
                });
    }

    private static void deleteDocument(Context c, Uri document) {
        try {
            DocumentsContract.deleteDocument(c.getContentResolver(), document);
        } catch (Exception ignored) {
            // the user can remove it by hand
        }
    }

    private void importVm(Uri source) {
        Context app = getApplicationContext();
        Jobs.start(this, getString(R.string.action_import_vm), null,
                getString(R.string.import_done), job -> {
                    try (ParcelFileDescriptor pfd =
                                 app.getContentResolver().openFileDescriptor(source, "r")) {
                        if (pfd == null) throw new IOException("cannot read the file");
                        try (InputStream in = new FileInputStream(pfd.getFileDescriptor())) {
                            VmArchive.importVm(app, new VmStore(app), in, pfd.getStatSize(),
                                    progress(job));
                        }
                    }
                });
    }

    private void importUtm(Uri tree) {
        Context app = getApplicationContext();
        Jobs.start(this, getString(R.string.action_import_utm), null,
                getString(R.string.utm_imported),
                job -> UtmImporter.importBundle(app, tree, progress(job)));
    }

    private void confirmClone(VmConfig vm) {
        long size = vm.hasInternalDisk()
                ? DiskInfo.usedBytes(new File(store.dir(vm), vm.diskFile)) : 0;
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.clone_title, vm.name))
                .setMessage(vm.diskUri.isEmpty()
                        ? getString(R.string.clone_text, Sizes.format(this, size))
                        : getString(R.string.clone_text_external))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_clone, (d, w) -> {
                    VmConfig now = store.get(vm.id);
                    if (!idle(now)) return;
                    Context app = getApplicationContext();
                    Jobs.start(this, getString(R.string.job_clone, vm.name), vm.id,
                            getString(R.string.clone_done, vm.name),
                            job -> VmCloner.cloneVm(app, new VmStore(app), now, progress(job)));
                })
                .show();
    }

    private void askDiskGrowth(VmConfig vm) {
        if (vm.hasSuspendState) {
            // The saved state would bring the old size back.
            new AlertDialog.Builder(this).setTitle(R.string.action_grow_disk)
                    .setMessage(R.string.grow_suspended)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        File disk = new File(store.dir(vm), vm.diskFile);
        long size = DiskInfo.virtualSize(disk);
        if (size < 0) {
            Toast.makeText(this, R.string.grow_unsupported, Toast.LENGTH_LONG).show();
            return;
        }
        long wholeGb = (size + (1L << 30) - 1) >> 30;
        EditText gb = new EditText(this);
        gb.setInputType(InputType.TYPE_CLASS_NUMBER);
        gb.setText(String.valueOf(Math.min(2048, Math.max(wholeGb + 1, wholeGb * 2))));
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.grow_title, vm.name))
                .setMessage(getString(R.string.grow_text, Sizes.format(this, size)))
                .setView(InputField.inDialog(this, gb))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_grow, (d, w) -> {
                    long target;
                    try {
                        target = Long.parseLong(gb.getText().toString().trim()) << 30;
                    } catch (NumberFormatException e) {
                        target = 0;
                    }
                    if (target <= size || target > 2048L << 30) {
                        Toast.makeText(this, getString(R.string.err_grow_size,
                                Sizes.format(this, size)), Toast.LENGTH_LONG).show();
                        return;
                    }
                    growDisk(vm, target);
                })
                .show();
    }

    private void growDisk(VmConfig vm, long bytes) {
        VmConfig now = store.get(vm.id);
        if (!idle(now) || now.hasSuspendState || !now.hasInternalDisk()) return;
        File disk = new File(store.dir(now), now.diskFile);
        Context app = getApplicationContext();
        Jobs.start(this, getString(R.string.job_grow, vm.name), vm.id,
                getString(R.string.grow_done, Sizes.format(this, bytes)),
                job -> QemuAssets.resize(app, disk, bytes));
    }
}
