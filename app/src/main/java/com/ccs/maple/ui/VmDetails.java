package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.net.Uri;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.QemuCommandBuilder;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.qemu.VmSession;
import com.ccs.maple.util.DiskInfo;
import com.ccs.maple.util.SharedFolder;
import com.ccs.maple.util.Sizes;

import java.io.File;

/** Everything about one VM on a single page: state, resources, devices and dates. */
final class VmDetails {
    private final Activity a;
    private final VmConfig vm;
    private final LinearLayout page;
    private final float density;

    private VmDetails(Activity a, VmConfig vm) {
        this.a = a;
        this.vm = vm;
        density = a.getResources().getDisplayMetrics().density;
        page = new LinearLayout(a);
        page.setOrientation(LinearLayout.VERTICAL);
        int side = (int) (24 * density);
        page.setPadding(side, (int) (8 * density), side, 0);
    }

    static void show(Activity a, VmStore store, VmConfig vm) {
        VmDetails d = new VmDetails(a, vm);
        d.fill(store.dir(vm));
        ScrollView scroll = new ScrollView(a);
        scroll.addView(d.page);
        new AlertDialog.Builder(a).setTitle(vm.name).setView(scroll)
                .setPositiveButton(R.string.action_close, null).show();
    }

    private void fill(File dir) {
        VmSession s = VmService.get(vm.id);
        VmSession live = s != null && s.isAlive() ? s : null;

        section(R.string.det_state);
        TextView state = row(R.string.det_state_now, a.getString(VmTexts.state(vm, live)));
        state.setTextColor(a.getColor(VmTexts.stateColor(vm, live)));
        if (live != null) {
            row(R.string.det_uptime, VmTexts.duration(a, live.uptimeMs()));
            long memory = live.memoryBytes();
            if (memory > 0) row(R.string.det_memory_now, Sizes.format(a, memory));
            float[] load = live.vcpuLoad();
            if (load.length > 0) {
                float sum = 0;
                for (float l : load) sum += l;
                row(R.string.det_cpu_now, Math.round(sum * 100 / load.length) + "%");
            }
        }
        row(R.string.det_last_start, vm.lastUsed > 0 ? VmTexts.date(a, vm.lastUsed)
                : a.getString(R.string.vm_never_started));
        row(R.string.det_created, VmTexts.date(a, vm.created));

        section(R.string.det_resources);
        row(R.string.det_ram, Sizes.format(a, (long) vm.ramMb << 20));
        String cores = String.valueOf(QemuCommandBuilder.cpuCount(vm));
        row(R.string.f_cpus, vm.cpus > 0 ? cores : a.getString(R.string.det_auto, cores));
        if (vm.hasInternalDisk()) {
            File disk = new File(dir, vm.diskFile);
            long size = DiskInfo.virtualSize(disk);
            if (size >= 0) row(R.string.det_disk_size, Sizes.format(a, size));
            row(R.string.det_disk_used, Sizes.format(a, DiskInfo.usedBytes(disk)));
        } else if (vm.diskUri.isEmpty()) {
            row(R.string.det_disk, a.getString(R.string.none));
        } else {
            row(R.string.det_disk, a.getString(R.string.det_disk_external,
                    QemuCommandBuilder.displayName(a, Uri.parse(vm.diskUri))));
        }
        long total = 0;
        File[] all = dir.listFiles();
        for (int i = 0; all != null && i < all.length; i++) total += DiskInfo.usedBytes(all[i]);
        row(R.string.det_storage, Sizes.format(a, total));

        section(R.string.det_system);
        row(R.string.f_os, a.getString(vm.os.labelRes));
        row(R.string.f_arch, (vm.isArm() ? "ARM64" : "x86-64") + ", "
                + (vm.isUefi() ? "UEFI" : "BIOS"));
        row(R.string.det_disc, !vm.hasCd() ? a.getString(R.string.none)
                : !vm.cdLabel.isEmpty() ? vm.cdLabel
                : vm.cdPath.isEmpty() ? a.getString(R.string.disc_unnamed)
                : new File(vm.cdPath).getName());
        row(R.string.f_resolution, vm.displayWidth + " × " + vm.displayHeight);
        row(R.string.det_network, a.getString(vm.network ? R.string.det_on : R.string.det_off)
                + (vm.portForwards.isEmpty() ? "" : "\n" + String.join("\n", vm.portForwards)));
        row(R.string.f_sound, a.getString(vm.sound ? R.string.det_on : R.string.det_off));
        row(R.string.sec_share, vm.sharedUri.isEmpty() ? a.getString(R.string.none)
                : SharedFolder.displayName(a, Uri.parse(vm.sharedUri)));
        row(R.string.det_screen_off, a.getString(vm.keepAwake ? R.string.det_goes_on
                : R.string.det_sleeps));
    }

    private void section(int title) {
        TextView t = new TextView(a);
        t.setText(title);
        t.setAllCaps(true);
        t.setTextSize(13);
        t.setTextColor(a.getColor(R.color.accent));
        t.setPadding(0, (int) (14 * density), 0, (int) (2 * density));
        page.addView(t);
    }

    private TextView row(int label, String value) {
        LinearLayout r = new LinearLayout(a);
        r.setPadding(0, (int) (4 * density), 0, (int) (4 * density));
        TextView l = new TextView(a);
        l.setText(label);
        l.setTextSize(14);
        l.setTextColor(a.getColor(R.color.text_secondary));
        TextView v = new TextView(a);
        v.setText(value);
        v.setTextSize(14);
        v.setTextColor(a.getColor(R.color.text_primary));
        v.setTextIsSelectable(true);
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        page.addView(r);
        return v;
    }
}
