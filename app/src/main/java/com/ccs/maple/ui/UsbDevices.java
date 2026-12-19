package com.ccs.maple.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.widget.Toast;

import com.ccs.maple.R;
import com.ccs.maple.qemu.VmSession;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Lets the user hand USB devices that are plugged into the phone (flash drives, adapters,
 * serial cables…) to the running VM. Android asks for permission per device; the device then
 * disappears from the phone and shows up inside the guest until it is given back.
 */
final class UsbDevices {
    private static final String ACTION_PERMISSION = "com.ccs.maple.USB_PERMISSION";

    private final Activity activity;
    private final VmSession session;
    private final UsbManager manager;
    private boolean registered;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        @SuppressWarnings("deprecation")
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (device == null) return;
            if (ACTION_PERMISSION.equals(action)) {
                if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    attach(device);
                } else {
                    toast(activity.getString(R.string.usb_denied));
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                // Unplugged from the phone: take it out of the guest as well.
                String name = device.getDeviceName();
                if (session.attachedUsb().contains(name)) {
                    new Thread(() -> session.detachUsb(name), "usb-detach").start();
                }
            }
        }
    };

    UsbDevices(Activity activity, VmSession session) {
        this.activity = activity;
        this.session = session;
        this.manager = (UsbManager) activity.getSystemService(Context.USB_SERVICE);
    }

    // Before Android 13 there is no "not exported" flag. A forged broadcast gains nothing:
    // opening a device Android has not granted still fails.
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    void register() {
        if (registered || manager == null) return;
        IntentFilter filter = new IntentFilter(ACTION_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) {
            // Only the system (and this app) may deliver these broadcasts.
            activity.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            activity.registerReceiver(receiver, filter);
        }
        registered = true;
    }

    void unregister() {
        if (!registered) return;
        registered = false;
        try {
            activity.unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {
            // already gone
        }
    }

    /** Shows the devices plugged into the phone; tapping one attaches or detaches it. */
    void show() {
        if (manager == null) {
            toast(activity.getString(R.string.usb_unsupported));
            return;
        }
        final List<UsbDevice> devices = new ArrayList<>(manager.getDeviceList().values());
        if (devices.isEmpty()) {
            new AlertDialog.Builder(activity)
                    .setTitle(R.string.m_usb)
                    .setMessage(R.string.usb_none)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        Set<String> attached = session.attachedUsb();
        CharSequence[] labels = new CharSequence[devices.size()];
        for (int i = 0; i < labels.length; i++) {
            UsbDevice d = devices.get(i);
            labels[i] = (attached.contains(d.getDeviceName()) ? "✓ " : "") + label(d);
        }
        new AlertDialog.Builder(activity)
                .setTitle(R.string.usb_pick)
                .setItems(labels, (dialog, which) -> toggle(devices.get(which)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static String label(UsbDevice d) {
        String name = d.getProductName();
        if (name == null || name.trim().isEmpty()) name = d.getManufacturerName();
        String ids = String.format(Locale.US, "%04x:%04x", d.getVendorId(), d.getProductId());
        return name == null || name.trim().isEmpty() ? ids : name.trim() + " (" + ids + ")";
    }

    private void toggle(UsbDevice device) {
        if (session.attachedUsb().contains(device.getDeviceName())) {
            new Thread(() -> {
                session.detachUsb(device.getDeviceName());
                toast(activity.getString(R.string.usb_detached, label(device)));
            }, "usb-detach").start();
            return;
        }
        if (manager.hasPermission(device)) {
            attach(device);
            return;
        }
        register();
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        // Android fills in the device and the user's answer, so the intent must be mutable;
        // naming our own package keeps it from being delivered anywhere else.
        PendingIntent pi = PendingIntent.getBroadcast(activity, 0,
                new Intent(ACTION_PERMISSION).setPackage(activity.getPackageName()), flags);
        manager.requestPermission(device, pi);
    }

    private void attach(UsbDevice device) {
        new Thread(() -> {
            try {
                UsbDeviceConnection conn = manager.openDevice(device);
                if (conn == null) throw new java.io.IOException("Android refused to open it");
                session.attachUsb(device, conn);
                toast(activity.getString(R.string.usb_attached, label(device)));
            } catch (Exception e) {
                toast(activity.getString(R.string.usb_attach_failed,
                        String.valueOf(e.getMessage())));
            }
        }, "usb-attach").start();
    }

    private void toast(String text) {
        activity.runOnUiThread(() -> {
            if (!activity.isDestroyed()) Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
        });
    }
}
