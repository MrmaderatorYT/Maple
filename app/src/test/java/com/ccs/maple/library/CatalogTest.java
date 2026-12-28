package com.ccs.maple.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.ccs.maple.util.Io;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public class CatalogTest {
    private static final String SHA = "ab".repeat(32);

    private static JSONObject entry(String id) throws JSONException {
        return new JSONObject().put("id", id).put("name", "Test OS")
                .put("url", "https://example.org/test.iso").put("fileName", id + ".iso")
                .put("checksum", new JSONObject().put("algo", "sha256").put("value", SHA));
    }

    private static Catalog parse(List<String> problems, JSONObject... entries) throws Exception {
        return Catalog.parse(new JSONObject().put("version", 1).put("generated", "2026-01-02")
                .put("entries", new JSONArray(List.of(entries))).toString(), problems);
    }

    /** The app checks a fetched catalog with the same rules, so the bundled one must pass too. */
    @Test
    public void bundledCatalogIsValid() throws Exception {
        List<String> problems = new ArrayList<>();
        String json = Io.readText(new File("src/main/assets/os_catalog.json"));
        Catalog c = Catalog.parse(json, problems);
        assertEquals(new ArrayList<>(), problems);
        assertEquals(new JSONObject(json).getJSONArray("entries").length(), c.entries.size());
        for (CatalogEntry e : c.entries) assertTrue(e.id, e.sizeBytes > 0);
    }

    @Test
    public void goodEntryIsAccepted() throws Exception {
        List<String> problems = new ArrayList<>();
        assertEquals(1, parse(problems, entry("a")).entries.size());
        assertTrue(problems.isEmpty());
    }

    @Test
    public void unsafeEntriesAreLeftOut() throws Exception {
        JSONObject[] bad = {
                entry("http").put("url", "http://example.org/test.iso"),
                entry("path").put("fileName", "../vms/x/config.json"),
                entry("hidden").put("fileName", ".nomedia"),
                entry("part").put("fileName", "other.iso.part"),
                entry("../x").put("fileName", "x.iso"),
                entry("nosum").put("checksum", new JSONObject().put("algo", "sha256")
                        .put("value", "")),
                entry("weak").put("checksum", new JSONObject().put("algo", "crc32")
                        .put("value", "00000000")),
                entry("ram").put("ramMb", 1 << 20),
        };
        for (JSONObject b : bad) {
            List<String> problems = new ArrayList<>();
            Catalog c = parse(problems, b, entry("good"));
            assertEquals(b.getString("id"), 1, c.entries.size());
            assertEquals("good", c.entries.get(0).id);
            assertEquals(1, problems.size());
        }
    }

    @Test
    public void duplicateIdsAreLeftOut() throws Exception {
        List<String> problems = new ArrayList<>();
        assertEquals(1, parse(problems, entry("a"), entry("a")).entries.size());
        assertEquals(1, problems.size());
    }

    @Test
    public void newerFormatIsRecognised() {
        assertThrows(Catalog.TooNewException.class, () -> Catalog.parse(
                "{\"version\":2,\"generated\":\"2030-01-01\",\"entries\":[]}", new ArrayList<>()));
    }
}
