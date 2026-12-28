package com.ccs.maple.library;

import android.content.Context;
import android.util.Log;

import com.ccs.maple.util.Io;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The list of operating systems that can be downloaded. One comes with the app; a newer one can
 * be fetched from Maple's source repository, but only when the user asks for it.
 */
public final class Catalog {
    private static final String TAG = "MapleLibrary";
    private static final String FILE = "os_catalog.json";
    private static final String URL =
            "https://raw.githubusercontent.com/MrmaderatorYT/Maple/main/app/src/main/assets/" + FILE;
    private static final int FORMAT = 1;
    private static final int MAX_BYTES = 1 << 20;

    /** The catalog was made for a newer version of the app. */
    public static final class TooNewException extends IOException {
    }

    /** When the catalog was made, as yyyy-MM-dd. */
    public final String generated;
    public final List<CatalogEntry> entries;

    private static Catalog current;

    private Catalog(String generated, List<CatalogEntry> entries) {
        this.generated = generated;
        this.entries = entries;
    }

    /** Reads a catalog. Entries that cannot be used are left out and named in {@code problems}. */
    static Catalog parse(String json, List<String> problems) throws IOException {
        try {
            JSONObject root = new JSONObject(json);
            if (root.getInt("version") > FORMAT) throw new TooNewException();
            String generated = root.getString("generated");
            if (!generated.matches("\\d{4}-\\d{2}-\\d{2}")) throw new IOException("bad date");
            JSONArray arr = root.getJSONArray("entries");
            List<CatalogEntry> out = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                String problem;
                CatalogEntry e = null;
                try {
                    e = CatalogEntry.fromJson(arr.getJSONObject(i));
                    problem = e.problem();
                    if (problem == null && !ids.add(e.id)) problem = "duplicate";
                } catch (JSONException x) {
                    problem = x.getMessage();
                }
                if (problem == null) out.add(e);
                else problems.add((e != null ? e.id : "#" + i) + ": " + problem);
            }
            return new Catalog(generated, out);
        } catch (JSONException e) {
            throw new IOException("bad catalog: " + e.getMessage());
        }
    }

    public static synchronized Catalog get(Context c) {
        if (current != null) return current;
        Catalog best;
        try (InputStream in = c.getAssets().open(FILE)) {
            best = parse(new String(Io.readAll(in), StandardCharsets.UTF_8), new ArrayList<>());
        } catch (IOException e) {
            throw new RuntimeException("Bad OS catalog", e);
        }
        File fetched = new File(c.getFilesDir(), FILE);
        if (fetched.isFile()) {
            try {
                Catalog f = parse(Io.readText(fetched), new ArrayList<>());
                // An app update may bring a newer list than the one fetched before.
                if (f.newerThan(best)) best = f;
            } catch (IOException e) {
                Log.w(TAG, "fetched catalog not usable", e);
            }
        }
        current = best;
        return best;
    }

    private boolean newerThan(Catalog other) {
        return generated.compareTo(other.generated) > 0 && !entries.isEmpty();
    }

    /** Fetches the latest catalog. Blocks. Returns true if it is newer than the one in use. */
    public static boolean update(Context c) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(URL).openConnection();
        String json;
        try {
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", Downloader.USER_AGENT);
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = conn.getInputStream()) {
                byte[] data = new byte[MAX_BYTES + 1];
                int n = 0;
                int r;
                while (n < data.length && (r = in.read(data, n, data.length - n)) > 0) n += r;
                if (n > MAX_BYTES) throw new IOException("the catalog is too large");
                json = new String(data, 0, n, StandardCharsets.UTF_8);
            }
        } finally {
            conn.disconnect();
        }
        List<String> problems = new ArrayList<>();
        Catalog fetched = parse(json, problems);
        if (!problems.isEmpty()) Log.w(TAG, "catalog entries skipped: " + problems);
        if (!fetched.newerThan(get(c))) return false;
        File tmp = new File(c.getFilesDir(), FILE + ".tmp");
        Io.writeText(tmp, json);
        if (!tmp.renameTo(new File(c.getFilesDir(), FILE))) {
            throw new IOException("cannot store the catalog");
        }
        synchronized (Catalog.class) {
            current = fetched;
        }
        return true;
    }
}
