package com.ccs.maple.library;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Downloads from a made-up mirror whose connections break in various ways. */
public class DownloaderTest {
    @Rule
    public final TemporaryFolder tmp = new TemporaryFolder();

    private static final byte[] FILE = new byte[300_000];
    /** Bytes sent before each connection breaks; connections after the last one are fine. */
    private static final List<Integer> BREAKS = new ArrayList<>();
    private static final List<String> RANGES = new ArrayList<>();
    /** Whether a broken connection looks like the end of the file instead of an error. */
    private static boolean silent;
    private static int status;
    private static String redirect;

    private static final class Mirror extends HttpURLConnection {
        private int from;

        Mirror(URL u) {
            super(u);
        }

        @Override
        public void connect() {
        }

        @Override
        public void disconnect() {
        }

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public int getResponseCode() {
            if (status != 0) return status;
            return getRequestProperty("Range") != null ? 206 : 200;
        }

        @Override
        public String getHeaderField(String name) {
            return "Location".equals(name) ? redirect : null;
        }

        @Override
        public long getContentLengthLong() {
            String range = getRequestProperty("Range");
            from = range == null ? 0 : Integer.parseInt(range.replaceAll("\\D", ""));
            return FILE.length - from;
        }

        @Override
        public InputStream getInputStream() {
            RANGES.add(getRequestProperty("Range"));
            if (BREAKS.isEmpty()) {
                return new ByteArrayInputStream(FILE, from, FILE.length - from);
            }
            int send = BREAKS.remove(0);
            boolean quiet = silent;
            return new ByteArrayInputStream(FILE, from, send) {
                @Override
                public synchronized int read(byte[] b, int off, int len) {
                    int n = super.read(b, off, len);
                    if (n < 0 && !quiet) throw broken();
                    return n;
                }
            };
        }

        /** read() above may not declare the exception that a real connection throws. */
        private static RuntimeException broken() {
            return sneak(new ProtocolException("unexpected end of stream"));
        }

        @SuppressWarnings("unchecked")
        private static <T extends Throwable> RuntimeException sneak(Throwable t) throws T {
            throw (T) t;
        }
    }

    @BeforeClass
    public static void mirror() {
        new Random(7).nextBytes(FILE);
        Downloader.retryStepMs = 1;
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null
                : new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL u) {
                        return new Mirror(u);
                    }
                });
    }

    @Before
    public void reset() {
        BREAKS.clear();
        RANGES.clear();
        silent = false;
        status = 0;
        redirect = null;
    }

    private File download() throws Exception {
        CatalogEntry e = CatalogEntry.fromJson(new JSONObject().put("id", "test").put("name", "T")
                .put("url", "https://mirror.test/t.iso").put("fileName", "t.iso")
                .put("sizeBytes", FILE.length).put("checksum", new JSONObject()
                        .put("algo", "sha256").put("value", "ab".repeat(32))));
        File part = new File(tmp.getRoot(), "t.iso.part");
        Downloader.downloadWithRetries(null, new Downloader.Task(e), part);
        return part;
    }

    @Test
    public void continuesWhereTheConnectionBroke() throws Exception {
        BREAKS.addAll(Arrays.asList(100_000, 50_000, 0));
        assertArrayEquals(FILE, Files.readAllBytes(download().toPath()));
        assertEquals(Arrays.asList(null, "bytes=100000-", "bytes=150000-", "bytes=150000-"),
                RANGES);
    }

    @Test
    public void earlyEndOfTheFileIsNotTakenForSuccess() throws Exception {
        silent = true;
        BREAKS.add(123_456);
        assertArrayEquals(FILE, Files.readAllBytes(download().toPath()));
    }

    @Test
    public void continuesAnEarlierDownload() throws Exception {
        File part = new File(tmp.getRoot(), "t.iso.part");
        Files.write(part.toPath(), Arrays.copyOf(FILE, 200_000));
        assertArrayEquals(FILE, Files.readAllBytes(download().toPath()));
        assertEquals(Arrays.asList("bytes=200000-"), RANGES);
    }

    @Test
    public void givesUpWhenNothingArrivesAnyMore() {
        for (int i = 0; i < 20; i++) BREAKS.add(0);
        assertThrows(ProtocolException.class, this::download);
        assertEquals(6, RANGES.size());
    }

    @Test
    public void errorsOfTheServerAreFinal() {
        status = 404;
        IOException e = assertThrows(IOException.class, this::download);
        assertTrue(e.getMessage(), e.getMessage().contains("404"));
    }

    @Test
    public void redirectAwayFromHttpsIsRefused() {
        status = 302;
        redirect = "http://mirror.test/t.iso";
        IOException e = assertThrows(IOException.class, this::download);
        assertTrue(e.getMessage(), e.getMessage().contains("non-HTTPS"));
    }
}
