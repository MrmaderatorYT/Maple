package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.library.Catalog;
import com.ccs.maple.library.CatalogEntry;
import com.ccs.maple.library.Downloader;
import com.ccs.maple.library.LibraryFiles;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.QemuAssets;
import com.ccs.maple.util.DiskInfo;
import com.ccs.maple.util.Sizes;
import com.ccs.maple.work.Job;
import com.ccs.maple.work.Jobs;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** OS library: free operating systems downloaded from their official mirrors. */
public final class LibraryActivity extends Activity implements Jobs.Listener {
    private static final int M_UPDATE = 1, M_FILES = 2;

    private List<CatalogEntry> entries;
    private BaseAdapter adapter;
    private VmStore store;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.action_library);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
        store = new VmStore(this);
        entries = Catalog.get(this).entries;
        ListView list = new ListView(this);
        setContentView(list);
        Insets.fit(list);
        final float d = getResources().getDisplayMetrics().density;

        adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return entries.size();
            }

            @Override
            public Object getItem(int position) {
                return entries.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row = (LinearLayout) convertView;
                if (row == null) {
                    row = new LinearLayout(LibraryActivity.this);
                    row.setOrientation(LinearLayout.VERTICAL);
                    int p = (int) (14 * d);
                    row.setPadding(p, p, p, p);
                    TextView title = new TextView(LibraryActivity.this);
                    title.setTextSize(17);
                    title.setTextColor(getColor(R.color.text_primary));
                    TextView sub = new TextView(LibraryActivity.this);
                    sub.setTextSize(13);
                    TextView status = new TextView(LibraryActivity.this);
                    status.setTextSize(13);
                    status.setTextColor(getColor(R.color.accent));
                    ProgressBar bar = new ProgressBar(LibraryActivity.this, null,
                            android.R.attr.progressBarStyleHorizontal);
                    bar.setMax(1000);
                    row.addView(title);
                    row.addView(sub);
                    row.addView(status);
                    row.addView(bar, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                CatalogEntry e = entries.get(position);
                ((TextView) row.getChildAt(0)).setText(e.title());
                ((TextView) row.getChildAt(1)).setText(getString(R.string.lib_needs,
                        e.isArm() ? "ARM64" : "x86-64",
                        Sizes.format(LibraryActivity.this, e.sizeBytes),
                        Sizes.format(LibraryActivity.this, (long) e.ramMb << 20),
                        Sizes.format(LibraryActivity.this, (long) e.diskGb << 30))
                        + "\n" + e.description);
                TextView status = (TextView) row.getChildAt(2);
                ProgressBar bar = (ProgressBar) row.getChildAt(3);
                Downloader.Task t = Downloader.task(e.id);
                boolean have = Downloader.imageFile(LibraryActivity.this, e).isFile();
                // A finished download says nothing any more once its image has been deleted.
                if (t == null || (t.phase == Downloader.Phase.DONE && !have)) {
                    status.setText(have ? R.string.lib_downloaded : R.string.lib_tap_to_download);
                    bar.setVisibility(View.GONE);
                } else {
                    status.setText(statusText(t));
                    boolean active = t.active();
                    bar.setVisibility(active ? View.VISIBLE : View.GONE);
                    bar.setIndeterminate(active && t.total <= 0);
                    if (t.total > 0) bar.setProgress((int) (t.done * 1000 / t.total));
                }
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> onEntry(entries.get(pos)));
    }

    private String statusText(Downloader.Task t) {
        switch (t.phase) {
            case DOWNLOADING:
                return getString(R.string.lib_downloading, Sizes.format(this, t.done),
                        Sizes.format(this, t.total));
            case VERIFYING:
                return getString(R.string.lib_verifying);
            case UNPACKING:
                return getString(R.string.lib_unpacking);
            case CREATING:
                return getString(R.string.lib_creating);
            case DONE:
                return getString(R.string.lib_done);
            case CANCELLED:
                return getString(R.string.lib_cancelled);
            default:
                return getString(R.string.lib_failed, t.error);
        }
    }

    private void onEntry(CatalogEntry e) {
        Downloader.Task t = Downloader.task(e.id);
        if (t != null && t.active()) {
            new AlertDialog.Builder(this)
                    .setTitle(e.title())
                    .setMessage(R.string.lib_cancel_question)
                    .setNegativeButton(R.string.action_keep, null)
                    .setPositiveButton(R.string.action_cancel_download,
                            (d, w) -> Downloader.cancel(e.id))
                    .show();
            return;
        }
        if (!QemuAssets.imgBinary(this).isFile()) {
            new AlertDialog.Builder(this).setTitle(R.string.err_no_qemu_title)
                    .setMessage(R.string.err_no_qemu_text)
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        File image = Downloader.imageFile(this, e);
        boolean have = image.isFile();
        String msg = e.description + "\n\n" + getString(have ? R.string.lib_confirm_reuse
                : R.string.lib_confirm, Sizes.format(this, e.sizeBytes), e.url)
                + "\n\n" + e.checksumAlgo.toUpperCase(Locale.ROOT) + ": " + e.checksumValue;
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(e.title())
                .setMessage(msg)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(have ? R.string.action_create_vm : R.string.action_download,
                        (d, w) -> Downloader.start(this, e));
        if (have) {
            b.setNeutralButton(R.string.lib_delete_image, (d, w) -> confirmDelete(image));
        }
        b.show();
    }

    // ------------------------------------------------------------------ downloaded images

    private void showFiles() {
        List<File> files = LibraryFiles.all(this);
        if (files.isEmpty()) {
            Toast.makeText(this, R.string.lib_no_files, Toast.LENGTH_LONG).show();
            return;
        }
        String[] items = new String[files.size()];
        long sum = 0;
        for (int i = 0; i < items.length; i++) {
            File f = files.get(i);
            long size = DiskInfo.usedBytes(f);
            sum += size;
            items[i] = f.getName() + "\n" + Sizes.format(this, size) + " · "
                    + (LibraryFiles.unfinished(f) ? getString(R.string.lib_file_unfinished)
                    : usage(LibraryFiles.usedBy(store, f)));
        }
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.lib_files_title, Sizes.format(this, sum)))
                .setItems(items, (d, which) -> confirmDelete(files.get(which)))
                .setNegativeButton(R.string.action_close, null)
                .show();
    }

    private String usage(List<VmConfig> users) {
        return users.isEmpty() ? getString(R.string.lib_file_unused)
                : getString(R.string.lib_file_used, names(users));
    }

    private static String names(List<VmConfig> vms) {
        List<String> out = new ArrayList<>();
        for (VmConfig vm : vms) out.add(vm.name);
        return String.join(", ", out);
    }

    private void confirmDelete(File image) {
        if (downloading(image)) {
            Toast.makeText(this, R.string.lib_file_busy, Toast.LENGTH_LONG).show();
            return;
        }
        List<VmConfig> users = LibraryFiles.usedBy(store, image);
        VmConfig blocker = LibraryFiles.blocker(users);
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(image.getName());
        if (blocker != null) {
            b.setMessage(getString(R.string.lib_file_in_use, blocker.name))
                    .setPositiveButton(android.R.string.ok, null).show();
            return;
        }
        String text = getString(R.string.lib_delete_confirm,
                Sizes.format(this, DiskInfo.usedBytes(image)));
        if (!users.isEmpty()) {
            text += "\n\n" + getString(R.string.lib_delete_users, names(users));
        }
        b.setMessage(text)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> {
                    // Things may have changed while the question was on the screen.
                    List<VmConfig> now = LibraryFiles.usedBy(store, image);
                    boolean ok = !downloading(image) && LibraryFiles.blocker(now) == null
                            && LibraryFiles.delete(store, image, now);
                    Toast.makeText(this, ok ? R.string.lib_deleted : R.string.lib_file_busy,
                            Toast.LENGTH_SHORT).show();
                    adapter.notifyDataSetChanged();
                })
                .show();
    }

    /** A download is writing this file, or is about to create a VM from it. */
    private boolean downloading(File f) {
        for (Downloader.Task t : Downloader.activeTasks()) {
            String n = f.getName();
            if (n.startsWith(t.entry.fileName)
                    || n.startsWith(Downloader.imageFile(this, t.entry).getName())) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ catalog update

    private void updateCatalog() {
        Toast.makeText(this, R.string.lib_updating, Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String text;
            try {
                text = getString(Catalog.update(getApplicationContext()) ? R.string.lib_updated
                        : R.string.lib_up_to_date);
            } catch (Catalog.TooNewException e) {
                text = getString(R.string.lib_too_new);
            } catch (Exception e) {
                text = getString(R.string.lib_update_failed, String.valueOf(e.getMessage()));
            }
            final String result = text;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                entries = Catalog.get(this).entries;
                adapter.notifyDataSetChanged();
                Toast.makeText(this, result, Toast.LENGTH_LONG).show();
            });
        }, "catalog-update").start();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        Jobs.addListener(this);
        adapter.notifyDataSetChanged();
    }

    @Override
    protected void onPause() {
        Jobs.removeListener(this);
        super.onPause();
    }

    @Override
    public void onJobsChanged() {
        adapter.notifyDataSetChanged();
    }

    @Override
    public boolean onJobFinished(Job job) {
        return JobMessages.show(this, job);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, M_UPDATE, 0, R.string.lib_update);
        menu.add(0, M_FILES, 0, R.string.lib_files);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == M_UPDATE) {
            updateCatalog();
            return true;
        }
        if (item.getItemId() == M_FILES) {
            showFiles();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
