package com.ccs.maple.library;

import android.content.Context;

import com.ccs.maple.model.VmConfig;
import com.ccs.maple.model.VmStore;
import com.ccs.maple.qemu.VmService;
import com.ccs.maple.work.Jobs;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The images kept by the OS library, and which VMs have them in their drive. */
public final class LibraryFiles {
    private LibraryFiles() {
    }

    /** Everything in the library, unfinished downloads included. */
    public static List<File> all(Context c) {
        File[] files = Downloader.libraryDir(c).listFiles(File::isFile);
        List<File> out = files == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(files));
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    public static boolean unfinished(File f) {
        return f.getName().endsWith(".part") || f.getName().endsWith(".tmp");
    }

    /** VMs that boot from {@code image} or have it in the CD drive. */
    public static List<VmConfig> usedBy(VmStore store, File image) {
        List<VmConfig> out = new ArrayList<>();
        for (VmConfig vm : store.list()) {
            if (vm.cdUri.isEmpty() && vm.cdPath.equals(image.getAbsolutePath())) out.add(vm);
        }
        return out;
    }

    /**
     * The first of {@code users} that needs the image right now: it is running, being copied, or
     * suspended (a saved state only resumes with the same disc in the drive). Null if none does.
     */
    public static VmConfig blocker(List<VmConfig> users) {
        for (VmConfig vm : users) {
            if (vm.hasSuspendState || VmService.isRunning(vm.id) || Jobs.forVm(vm.id) != null) {
                return vm;
            }
        }
        return null;
    }

    /** Deletes the image and empties the CD drives it was in. */
    public static boolean delete(VmStore store, File image, List<VmConfig> users) {
        if (!image.delete()) return false;
        for (VmConfig vm : users) {
            vm.cdPath = "";
            vm.cdLabel = "";
            vm.cdIsDiskImage = false;
            vm.bootCdFirst = false;
            store.save(vm);
        }
        return true;
    }
}
