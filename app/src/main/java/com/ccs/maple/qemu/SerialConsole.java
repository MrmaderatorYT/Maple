package com.ccs.maple.qemu;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;
import android.util.Log;

import com.ccs.maple.console.TerminalEmulator;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The guest's first serial port. The connection and the terminal state live as long as the VM
 * does, so the console screen keeps its contents while no activity is showing it.
 */
public final class SerialConsole implements Closeable, TerminalEmulator.Listener {
    private static final String TAG = "MapleSerial";

    public final TerminalEmulator terminal = new TerminalEmulator(80, 24);
    private final String socketPath;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();
    private volatile LocalSocket socket;
    private volatile OutputStream out;
    private volatile boolean closed;
    private volatile Runnable onChange;

    SerialConsole(String socketPath) {
        this.socketPath = socketPath;
        terminal.setListener(this);
    }

    /** Called (on a background thread) whenever the screen changes. */
    public void setOnChange(Runnable r) {
        onChange = r;
    }

    void start() {
        Thread t = new Thread(this::run, "vm-serial");
        t.setDaemon(true);
        t.start();
    }

    private void run() {
        // QEMU creates the socket while it parses its command line.
        long deadline = SystemClock.elapsedRealtime() + 30000;
        LocalSocket s = null;
        while (!closed && SystemClock.elapsedRealtime() < deadline) {
            if (new File(socketPath).exists()) {
                LocalSocket candidate = new LocalSocket();
                try {
                    candidate.connect(new LocalSocketAddress(socketPath,
                            LocalSocketAddress.Namespace.FILESYSTEM));
                    s = candidate;
                    break;
                } catch (IOException e) {
                    try {
                        candidate.close();
                    } catch (IOException ignored) {
                        // nothing to do
                    }
                }
            }
            SystemClock.sleep(150);
        }
        if (s == null) return;
        socket = s;
        try {
            out = s.getOutputStream();
            InputStream in = s.getInputStream();
            byte[] buf = new byte[4096];
            int n;
            while (!closed && (n = in.read(buf)) > 0) terminal.feed(buf, 0, n);
        } catch (IOException e) {
            if (!closed) Log.d(TAG, "serial closed: " + e.getMessage());
        }
    }

    /** Sends bytes to the guest, as if typed on the serial terminal. */
    public void write(byte[] data) {
        if (closed || data == null || data.length == 0) return;
        writer.execute(() -> {
            OutputStream o = out;
            if (o == null) return;
            try {
                o.write(data);
                o.flush();
            } catch (IOException e) {
                Log.d(TAG, "serial write failed: " + e.getMessage());
            }
        });
    }

    @Override
    public void onScreenChanged() {
        Runnable r = onChange;
        if (r != null) r.run();
    }

    @Override
    public void onReply(byte[] data) {
        write(data);
    }

    @Override
    public void close() {
        closed = true;
        writer.shutdownNow();
        LocalSocket s = socket;
        if (s != null) {
            try {
                s.shutdownInput();
            } catch (IOException ignored) {
                // already closed
            }
            try {
                s.close();
            } catch (IOException ignored) {
                // already closed
            }
        }
    }
}
