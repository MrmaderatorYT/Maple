package com.ccs.maple.ui;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.QemuCommandBuilder;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.qemu.VmSession;
import com.ccs.maple.util.DiskInfo;
import com.ccs.maple.util.Sizes;
import com.ccs.maple.util.Thumbnail;
import com.ccs.maple.work.Job;
import com.ccs.maple.work.Jobs;
import com.ccs.maple.work.WorkService;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The cards of the VM list: what each VM is, what it was given and whether it is on. */
final class VmListAdapter extends BaseAdapter {

    interface MenuOpener {
        void open(View anchor, VmConfig vm);
    }

    /** What has to be read from the VM's files; collected off the main thread. */
    private static final class Files {
        long diskSize = -1;
        long diskUsed;
        long thumbVersion;
        Bitmap thumb;
    }

    private final Activity activity;
    private final VmStore store;
    private final MenuOpener menu;
    private final List<VmConfig> vms = new ArrayList<>();
    private final Map<String, Files> files = new HashMap<>();
    private final ExecutorService reader = Executors.newSingleThreadExecutor();

    VmListAdapter(Activity activity, VmStore store, MenuOpener menu) {
        this.activity = activity;
        this.store = store;
        this.menu = menu;
    }

    void setVms(List<VmConfig> list) {
        vms.clear();
        vms.addAll(list);
        notifyDataSetChanged();
        List<VmConfig> snapshot = new ArrayList<>(list);
        Map<String, Files> known = new HashMap<>(files);
        reader.execute(() -> {
            Map<String, Files> fresh = new HashMap<>();
            for (VmConfig vm : snapshot) fresh.put(vm.id, read(vm, known.get(vm.id)));
            activity.runOnUiThread(() -> {
                files.clear();
                files.putAll(fresh);
                notifyDataSetChanged();
            });
        });
    }

    void close() {
        reader.shutdown();
    }

    private Files read(VmConfig vm, Files before) {
        Files f = new Files();
        File dir = store.dir(vm);
        if (vm.hasInternalDisk()) {
            File disk = new File(dir, vm.diskFile);
            f.diskSize = DiskInfo.virtualSize(disk);
            f.diskUsed = DiskInfo.usedBytes(disk);
        }
        f.thumbVersion = Thumbnail.version(dir);
        if (f.thumbVersion != 0) {
            f.thumb = before != null && before.thumbVersion == f.thumbVersion ? before.thumb
                    : Thumbnail.load(dir);
        }
        return f;
    }

    @Override
    public int getCount() {
        return vms.size();
    }

    @Override
    public VmConfig getItem(int position) {
        return vms.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View row, ViewGroup parent) {
        if (row == null) {
            row = activity.getLayoutInflater().inflate(R.layout.item_vm, parent, false);
            View frame = row.findViewById(R.id.thumb_frame);
            frame.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            frame.setClipToOutline(true);
            // Or the row itself could not be clicked. ImageButton ignores this in a layout file.
            row.findViewById(R.id.more).setFocusable(false);
        }
        VmConfig vm = vms.get(position);
        VmSession s = VmService.get(vm.id);
        VmSession live = s != null && s.isAlive() ? s : null;
        Job job = Jobs.forVm(vm.id);
        Files f = files.get(vm.id);

        text(row, R.id.name, vm.name);
        String os = activity.getString(vm.os.labelRes);
        text(row, R.id.system, os + " · " + (vm.isArm() ? "ARM64" : "x86-64"));
        text(row, R.id.resources, resources(vm, f));

        TextView state = row.findViewById(R.id.state);
        int color = activity.getColor(job != null ? R.color.accent
                : VmTexts.stateColor(vm, live));
        state.setText(job != null ? job.title : activity.getString(VmTexts.state(vm, live)));
        state.setTextColor(color);
        state.setCompoundDrawableTintList(ColorStateList.valueOf(color));

        ProgressBar bar = row.findViewById(R.id.progress);
        bar.setVisibility(job != null ? View.VISIBLE : View.GONE);
        if (job != null) {
            bar.setIndeterminate(job.percent() < 0);
            bar.setProgress(Math.max(0, job.percent()));
        }
        text(row, R.id.usage, job != null ? WorkService.describe(activity, job)
                : VmTexts.usage(activity, vm, live));

        ImageView thumb = row.findViewById(R.id.thumb);
        thumb.setImageBitmap(f != null ? f.thumb : null);
        thumb.setAlpha(live != null ? 1f : 0.45f);
        text(row, R.id.thumb_letter, f != null && f.thumb != null ? "" : os.substring(0, 1));

        View more = row.findViewById(R.id.more);
        more.setOnClickListener(v -> menu.open(v, vm));
        return row;
    }

    /** "RAM 512 MB · Disk 2 GB (88 MB used) · 4 cores", each part kept on one line. */
    private String resources(VmConfig vm, Files f) {
        List<String> parts = new ArrayList<>();
        parts.add(activity.getString(R.string.res_ram,
                Sizes.format(activity, (long) vm.ramMb << 20)));
        if (!vm.diskUri.isEmpty()) {
            parts.add(activity.getString(R.string.res_disk_external));
        } else if (vm.diskFile.isEmpty()) {
            parts.add(activity.getString(R.string.res_disk_none));
        } else if (f != null) {
            String used = Sizes.format(activity, f.diskUsed);
            parts.add(f.diskSize < 0 ? activity.getString(R.string.res_disk_used, used)
                    : activity.getString(R.string.res_disk, Sizes.format(activity, f.diskSize),
                            used));
        }
        int cores = QemuCommandBuilder.cpuCount(vm);
        parts.add(activity.getResources().getQuantityString(R.plurals.res_cores, cores, cores));
        for (int i = 0; i < parts.size(); i++) parts.set(i, parts.get(i).replace(' ', '\u00a0'));
        return String.join(" · ", parts);
    }

    private static void text(View row, int id, CharSequence value) {
        ((TextView) row.findViewById(id)).setText(value);
    }
}
