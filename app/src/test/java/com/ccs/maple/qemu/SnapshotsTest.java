package com.ccs.maple.qemu;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

public class SnapshotsTest {
    private static final String QUERY_BLOCK = "{\"return\":["
            + "{\"device\":\"cd0\",\"inserted\":{\"image\":{\"format\":\"raw\"}}},"
            + "{\"device\":\"hd0\",\"inserted\":{\"image\":{\"format\":\"qcow2\",\"snapshots\":["
            + "{\"id\":\"1\",\"name\":\"maple-suspend\",\"vm-state-size\":900,\"date-sec\":300,"
            + "\"vm-clock-sec\":5},"
            + "{\"id\":\"2\",\"name\":\"before-update\",\"vm-state-size\":123456,"
            + "\"date-sec\":100,\"vm-clock-sec\":42},"
            + "{\"id\":\"3\",\"name\":\"my snapshot\",\"vm-state-size\":7,\"date-sec\":200,"
            + "\"vm-clock-sec\":43}]}}}]}";

    @Test
    public void listsUserSnapshotsOfTheMainDiskNewestFirst() throws Exception {
        List<Snapshots.Info> list = Snapshots.fromQueryBlock(new JSONObject(QUERY_BLOCK));
        assertEquals("the automatic suspend state is hidden", 2, list.size());
        assertEquals("my snapshot", list.get(0).name);
        assertEquals("before-update", list.get(1).name);
        assertEquals(123456, list.get(1).stateSize);
        assertEquals(100, list.get(1).dateSec);
    }

    @Test
    public void snapshotWithOddNameIsAddressedById() throws Exception {
        List<Snapshots.Info> list = Snapshots.fromQueryBlock(new JSONObject(QUERY_BLOCK));
        assertEquals("a name with a space would split the monitor command", "3",
                list.get(0).ref());
        assertEquals("before-update", list.get(1).ref());
    }

    @Test
    public void noDiskOrNoSnapshotsGivesAnEmptyList() throws Exception {
        assertTrue(Snapshots.fromQueryBlock(new JSONObject("{\"return\":[]}")).isEmpty());
        assertTrue(Snapshots.fromQueryBlock(new JSONObject(
                "{\"return\":[{\"device\":\"hd0\"}]}")).isEmpty());
        assertTrue(Snapshots.parse(null).isEmpty());
    }

    @Test
    public void tagsAreReducedToOneSafeWord() {
        assertEquals("before-update", Snapshots.sanitizeTag("before-update"));
        assertEquals("my_snapshot", Snapshots.sanitizeTag("my snapshot"));
        assertEquals("a_b", Snapshots.sanitizeTag("  a ;; b  "));
        assertEquals("", Snapshots.sanitizeTag("  ;;  "));
        assertEquals("", Snapshots.sanitizeTag("Знімок"));
        assertEquals("a number alone would be read as an id", "s42", Snapshots.sanitizeTag("42"));
        assertEquals("2026-11-27_10-30", Snapshots.sanitizeTag("2026-11-27_10-30"));
        assertEquals(60, Snapshots.sanitizeTag(new String(new char[200]).replace('\0', 'x'))
                .length());
    }
}
