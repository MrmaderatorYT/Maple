package com.ccs.maple.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.console.TerminalView;
import com.ccs.maple.qemu.SerialConsole;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.qemu.VmSession;

/** The guest's serial port as a text terminal. */
public final class ConsoleActivity extends Activity implements VmSession.Listener,
        TerminalView.Callback {
    private static final String EXTRA_ID = "vm";

    public static Intent intent(Context c, String vmId) {
        return new Intent(c, ConsoleActivity.class).putExtra(EXTRA_ID, vmId);
    }

    private VmSession session;
    private SerialConsole console;
    private TerminalView view;
    private Button ctrlButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        session = VmService.get(getIntent().getStringExtra(EXTRA_ID));
        console = session != null ? session.serial() : null;
        if (console == null) {
            Toast.makeText(this, R.string.console_unavailable, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        setTitle(getString(R.string.console_title, session.vm.name));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF101012);
        view = new TerminalView(this);
        view.attach(console.terminal, console::write, this);
        root.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0,
                1f));

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setBackgroundColor(0xFF1B1B1F);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout keys = new LinearLayout(this);
        scroll.addView(keys);
        addKey(keys, "⌨", v -> showKeyboard());
        addKey(keys, "Esc", v -> view.sendEscape("\u001b"));
        addKey(keys, "Tab", v -> view.sendEscape("\t"));
        ctrlButton = addKey(keys, "Ctrl", v -> view.toggleStickyCtrl());
        addKey(keys, "←", v -> view.sendEscape("\u001b[D"));
        addKey(keys, "↑", v -> view.sendEscape("\u001b[A"));
        addKey(keys, "↓", v -> view.sendEscape("\u001b[B"));
        addKey(keys, "→", v -> view.sendEscape("\u001b[C"));
        addKey(keys, "Home", v -> view.sendEscape("\u001b[H"));
        addKey(keys, "End", v -> view.sendEscape("\u001b[F"));
        addKey(keys, "PgUp", v -> view.sendEscape("\u001b[5~"));
        addKey(keys, "PgDn", v -> view.sendEscape("\u001b[6~"));
        for (String sym : new String[]{"/", "-", "|", "~", ":", "_"}) {
            addKey(keys, sym, v -> view.sendText(sym));
        }
        addKey(keys, getString(R.string.m_paste), v -> paste());
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(root);
        Insets.fit(root);

        console.setOnChange(view::postInvalidate);
        session.addListener(this);
        view.requestFocus();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private Button addKey(LinearLayout bar, String label, View.OnClickListener l) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setMinWidth(dp(44));
        b.setMinimumWidth(dp(44));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setFocusable(false);
        b.setOnClickListener(l);
        bar.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(40)));
        return b;
    }

    private void showKeyboard() {
        view.requestFocus();
        getSystemService(InputMethodManager.class).showSoftInput(view, 0);
    }

    private void paste() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        ClipData clip = cm != null ? cm.getPrimaryClip() : null;
        if (clip == null || clip.getItemCount() == 0) {
            Toast.makeText(this, R.string.paste_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        if (text != null) view.sendText(text);
    }

    @Override
    public void onTerminalTapped() {
        showKeyboard();
    }

    @Override
    public void onStickyCtrlChanged(boolean on) {
        if (ctrlButton != null) {
            ctrlButton.setTextColor(on ? getColor(R.color.accent) : Color.WHITE);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (view != null && view.handleKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onVmStateChanged(VmSession s) {
        if (s.state() == VmSession.State.STOPPED) runOnUiThread(this::finish);
    }

    @Override
    public void onVmMessage(VmSession s, String message) {
        // shown by the VM screen
    }

    @Override
    protected void onDestroy() {
        if (console != null) console.setOnChange(null);
        if (session != null) session.removeListener(this);
        super.onDestroy();
    }
}
