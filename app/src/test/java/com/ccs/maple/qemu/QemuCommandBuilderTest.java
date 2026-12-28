package com.ccs.maple.qemu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ccs.maple.model.OsType;
import com.ccs.maple.model.VmConfig;

import org.junit.Test;

public class QemuCommandBuilderTest {
    @Test
    public void formatForNameMapsKnownExtensions() {
        assertEquals("qcow2", QemuCommandBuilder.formatForName("disk.qcow2"));
        assertEquals("vhdx", QemuCommandBuilder.formatForName("WIN.VHDX"));
        assertEquals("vpc", QemuCommandBuilder.formatForName("old.vhd"));
        assertEquals("vmdk", QemuCommandBuilder.formatForName("box.vmdk"));
        assertEquals("vdi", QemuCommandBuilder.formatForName("box.vdi"));
        assertEquals("parallels", QemuCommandBuilder.formatForName("mac.hdd"));
        assertEquals("dmg", QemuCommandBuilder.formatForName("disk.dmg"));
        assertEquals("raw", QemuCommandBuilder.formatForName("usb.img"));
    }

    @Test
    public void unknownExtensionLetsQemuProbe() {
        assertNull(QemuCommandBuilder.formatForName("notes.txt"));
        assertNull(QemuCommandBuilder.formatForName(null));
    }

    private static VmConfig vm() {
        VmConfig vm = new VmConfig();
        vm.name = "Debian";
        vm.cpus = 1;
        vm.diskFile = "disk.qcow2";
        return vm;
    }

    private interface Edit {
        void apply(VmConfig vm);
    }

    private static boolean keepsHardware(Edit edit) {
        VmConfig vm = vm();
        edit.apply(vm);
        return QemuCommandBuilder.hardwareKey(vm()).equals(QemuCommandBuilder.hardwareKey(vm));
    }

    @Test
    public void suspendedStateSurvivesSettingsOfThePhoneSide() {
        assertTrue(keepsHardware(vm -> vm.name = "Server"));
        assertTrue(keepsHardware(vm -> vm.portForwards.add("tcp:2222:22")));
        assertTrue(keepsHardware(vm -> vm.lanAccess = true));
        assertTrue(keepsHardware(vm -> vm.inputMode = VmConfig.INPUT_TOUCH));
        assertTrue(keepsHardware(vm -> vm.pointerSpeed = 200));
        assertTrue(keepsHardware(vm -> vm.scaling = VmConfig.SCALE_STRETCH));
        assertTrue(keepsHardware(vm -> vm.orientation = VmConfig.ORIENT_LANDSCAPE));
        assertTrue(keepsHardware(vm -> vm.highRefresh = false));
        assertTrue(keepsHardware(vm -> vm.suspendOnStop = true));
        assertTrue(keepsHardware(vm -> vm.sharedUri = "content://folder"));
        assertTrue(keepsHardware(vm -> vm.sharedWritable = true));
        // Without a disc "boot from CD first" has no effect.
        assertTrue(keepsHardware(vm -> vm.bootCdFirst = true));
        // The profile only matters when it decides the number of processors.
        assertTrue(keepsHardware(vm -> vm.profile = VmConfig.PROFILE_MAX));
    }

    @Test
    public void suspendedStateDoesNotSurviveOtherHardware() {
        assertFalse(keepsHardware(vm -> vm.arch = VmConfig.ARCH_AARCH64));
        assertFalse(keepsHardware(vm -> vm.os = OsType.WIN_10));
        assertFalse(keepsHardware(vm -> vm.firmware = VmConfig.FW_UEFI));
        assertFalse(keepsHardware(vm -> vm.ramMb = 2048));
        assertFalse(keepsHardware(vm -> vm.cpus = 2));
        assertFalse(keepsHardware(vm -> vm.diskFile = ""));
        assertFalse(keepsHardware(vm -> vm.diskUri = "content://disk"));
        assertFalse(keepsHardware(vm -> vm.cdUri = "content://disc"));
        assertFalse(keepsHardware(vm -> vm.network = false));
        assertFalse(keepsHardware(vm -> vm.sound = false));
        assertFalse(keepsHardware(vm -> vm.serialConsole = true));
        assertFalse(keepsHardware(vm -> vm.displayWidth = 800));
    }
}
