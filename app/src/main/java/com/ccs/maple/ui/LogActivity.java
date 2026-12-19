package com.ccs.maple.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.qemu.VmSession;
import com.ccs.maple.util.Io;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Everything worth sending along with a bug report about one VM: app and device, the VM's
 * settings, the QEMU command line, what QEMU printed, and the app's own recent log lines.
 */
public final class LogActivity extends Activity {
    private static final String EXTRA_ID = "vm";
    /** Sharing goes through an Intent, which cannot carry much more than this. */
    private static final int MAX_CHARS = 120_000;

    public static Intent intent(Context c, String vmId) {
        return new Intent(c, LogActivity.class).putExtra(EXTRA_ID, vmId);
    }

    private TextView text;
    private String report = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        VmStore store = new VmStore(this);
        VmConfig vm = store.get(getIntent().getStringExtra(EXTRA_ID));
        if (vm == null) {
            finish();
            return;
        }
        setTitle(getString(R.string.log_title, vm.name));

        text = new TextView(this);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(11);
        text.setTextIsSelectable(true);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        text.setPadding(pad, pad, pad, pad);
        text.setText(R.string.snap_loading);
        HorizontalScrollView across = new HorizontalScrollView(this);
        across.addView(text);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(across);
        setContentView(scroll);
        Insets.fit(scroll);

        final File dir = store.dir(vm);
        new Thread(() -> {
            final String built = build(vm, dir);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                report = built;
                text.setText(built);
            });
        }, "log-read").start();
    }

    private String build(VmConfig vm, File dir) {
        StringBuilder sb = new StringBuilder();
        String version = "?";
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            version = pi.versionName + " (" + pi.getLongVersionCode() + ")";
        } catch (Exception ignored) {
            // keep "?"
        }
        sb.append("Maple ").append(version).append('\n');
        sb.append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(", Android ")
                .append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT)
                .append("), ").append(Build.VERSION.SDK_INT >= 31 ? Build.SOC_MODEL : Build.HARDWARE)
                .append('\n');

        sb.append("\n=== VM ===\n");
        sb.append(vm.name).append(": ").append(vm.os.name()).append(", ").append(vm.arch)
                .append(", ").append(vm.firmware).append(", ").append(vm.ramMb).append(" MB, ")
                .append(vm.cpus == 0 ? vm.profile : vm.cpus + " cpus").append('\n');
        VmSession s = VmService.get(vm.id);
        sb.append("state: ").append(s != null ? s.state().name() : "STOPPED").append('\n');
        if (s != null && s.lastError() != null) {
            sb.append("last error: ").append(s.lastError()).append('\n');
        }

        sb.append("\n=== QEMU command ===\n").append(read(new File(dir, "cmdline.txt")));
        sb.append("\n\n=== QEMU output ===\n").append(read(new File(dir, "qemu.log")));
        sb.append("\n\n=== App log ===\n").append(appLog());
        if (sb.length() > MAX_CHARS) {
            // Keep the header and the most recent lines.
            String head = sb.substring(0, 4000);
            String tail = sb.substring(sb.length() - (MAX_CHARS - 4100));
            return head + "\n[…]\n" + tail;
        }
        return sb.toString();
    }

    private static String read(File f) {
        if (!f.isFile()) return "(none)";
        String t = Io.tail(f, 60_000).trim();
        return t.isEmpty() ? "(empty)" : t;
    }

    /** This app's own recent log lines; Android does not let it read anyone else's. */
    private static String appLog() {
        try {
            Process p = new ProcessBuilder("logcat", "-d", "-t", "400", "-v", "time",
                    "MapleVm:V", "MapleShare:V", "MapleSerial:V", "maple-native:V",
                    "AndroidRuntime:E", "*:S").redirectErrorStream(true).start();
            String out;
            try (InputStream in = p.getInputStream()) {
                out = new String(Io.readAll(in), StandardCharsets.UTF_8).trim();
            }
            p.waitFor();
            return out.isEmpty() ? "(empty)" : out;
        } catch (Exception e) {
            return "(unavailable: " + e.getMessage() + ")";
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, R.string.action_share).setShowAsAction(
                MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        menu.add(0, 2, 0, R.string.action_copy);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (report.isEmpty()) return super.onOptionsItemSelected(item);
        if (item.getItemId() == 1) {
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, getTitle().toString())
                    .putExtra(Intent.EXTRA_TEXT, report);
            startActivity(Intent.createChooser(send, getString(R.string.action_share)));
            return true;
        }
        if (item.getItemId() == 2) {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(getTitle(), report));
                Toast.makeText(this, R.string.log_copied, Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}
