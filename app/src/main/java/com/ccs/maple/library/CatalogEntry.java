package com.ccs.maple.library;

import com.ccs.maple.util.Fat32Image;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/** One downloadable operating system image; see {@link Catalog}. */
public final class CatalogEntry {
    public String id;
    public String name;
    public String version;
    public String variant;
    public String arch;
    public String os;
    public String media;
    public String url;
    public String fileName;
    public long sizeBytes;
    public String compression;
    public String innerFile;
    public String checksumAlgo;
    public String checksumValue;
    public String firmware;
    public int ramMb;
    public int diskGb;
    public String homepage;
    public String description;

    public String title() {
        StringBuilder sb = new StringBuilder(name);
        if (!version.isEmpty()) sb.append(' ').append(version);
        if (!variant.isEmpty()) sb.append(" · ").append(variant);
        return sb.toString();
    }

    public boolean isArm() {
        return "aarch64".equals(arch);
    }

    static CatalogEntry fromJson(JSONObject o) throws JSONException {
        CatalogEntry e = new CatalogEntry();
        e.id = o.getString("id");
        e.name = o.getString("name");
        e.version = o.optString("version", "");
        e.variant = o.optString("variant", "");
        e.arch = o.optString("arch", "x86_64");
        e.os = o.optString("os", "linux");
        e.media = o.optString("media", "iso");
        e.url = o.getString("url");
        e.fileName = o.getString("fileName");
        e.sizeBytes = o.optLong("sizeBytes", 0);
        e.compression = o.optString("compression", "none");
        e.innerFile = o.optString("innerFile", "");
        JSONObject sum = o.getJSONObject("checksum");
        e.checksumAlgo = sum.getString("algo").toLowerCase(Locale.ROOT);
        e.checksumValue = sum.getString("value").toLowerCase(Locale.ROOT);
        e.firmware = o.optString("firmware", "bios");
        e.ramMb = o.optInt("ramMb", 1024);
        e.diskGb = o.optInt("diskGb", 8);
        e.homepage = o.optString("homepage", "");
        e.description = o.optString("description", "");
        return e;
    }

    /**
     * What is wrong with this entry, or null. The catalog can come from the network, so nothing
     * in it may name a file outside the library or an unchecked download.
     */
    String problem() {
        if (!id.matches("[a-z0-9][a-z0-9._-]{0,79}")) return "id";
        if (name.trim().isEmpty() || name.length() > 80) return "name";
        if (!url.startsWith("https://")) return "url";
        if (fileName.length() > 120 || !fileName.matches("[A-Za-z0-9][A-Za-z0-9._+-]*")
                || !Fat32Image.validName(fileName) || fileName.endsWith(".part")
                || fileName.endsWith(".tmp")) {
            return "fileName";
        }
        int digits;
        switch (checksumAlgo) {
            case "md5": // some publishers offer nothing better
                digits = 32;
                break;
            case "sha256":
                digits = 64;
                break;
            case "sha512":
                digits = 128;
                break;
            default:
                return "checksum";
        }
        if (!checksumValue.matches("[0-9a-f]{" + digits + "}")) return "checksum";
        if (!arch.equals("x86_64") && !arch.equals("aarch64") && !arch.equals("i386")) {
            return "arch";
        }
        if (!media.equals("iso") && !media.equals("img")) return "media";
        if (!compression.matches("none|gz|xz|zip")) return "compression";
        if (!firmware.equals("bios") && !firmware.equals("uefi")) return "firmware";
        if (ramMb < 16 || ramMb > 16384) return "ramMb";
        if (diskGb < 0 || diskGb > 2048) return "diskGb";
        return null;
    }
}
