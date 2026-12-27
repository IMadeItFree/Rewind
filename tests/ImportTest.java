package free.rewind;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Android runtime checks, without account access, UI or storage permissions.
 * Run free.rewind.ImportTest with app_process, or invoke main from a Robolectric test.
 */
public final class ImportTest {
    private static final String ID = "A1B2C3D4-E5F6-47A8-9B0C-1D2E3F4A5B6C";
    private static final String BASE = "2024-03-16_" + ID;
    private static final String KEY = "a1b2c3d4e5f647a89b0c1d2e3f4a5b6c";
    private static final long T = Instant.parse("2024-03-15T18:22:07Z").toEpochMilli();
    private static final long DAY = Instant.parse("2024-03-16T12:00:00Z").toEpochMilli();
    private static final String JSON = "{\"Saved Media\":[{\"Date\":\"2024-03-15 18:22:07 UTC\","
            + "\"Location\":\"0,0\",\"Media Type\":\"Image\",\"Media Download Url\":\"\","
            + "\"Download Link\":\"https://example.invalid/?uid=private&sid=different&mid="
            + ID + "&token=secret\"}]}";

    // Signatures and payloads exercise streaming and type recognition. Full decode is the sink's job.
    private static final byte[] JPG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 0, 1, 2, 3};
    private static final byte[] PNG = {(byte)0x89, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13,
            73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1};

    private static class Sink implements Importer.Sink {
        boolean cancel;
        final Map<String, Long> dates = new HashMap<>();
        final Map<String, byte[]> files = new HashMap<>();
        final Map<String, String> types = new HashMap<>();
        final Map<String, Long> days = new HashMap<>();
        final List<String> issues = new ArrayList<>();
        @Override public boolean cancelled() { return cancel; }
        @Override public void progress(String text) { }
        @Override public void date(String key, long t) throws Exception { dates.put(key, t); }
        @Override public void skipped(String text) { issues.add(text); }
        @Override public void media(String name, String mime, long t, InputStream in) throws Exception {
            check(!name.contains("/") && !name.contains("\\") && !name.contains("\u202e"));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buf = new byte[4001];
            for (int n; (n = in.read(buf)) != -1;) bytes.write(buf, 0, n);
            files.put(name, bytes.toByteArray());
            types.put(name, mime);
            days.put(name, t);
        }
    }

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }
    private static ByteArrayInputStream data(byte[] bytes) { return new ByteArrayInputStream(bytes); }
    private static ByteArrayInputStream data(String text) { return data(bytes(text)); }
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Import check failed");
    }
    private static byte[] zip(Object... parts) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (int i = 0; i < parts.length; i += 2) {
                out.putNextEntry(new ZipEntry((String) parts[i]));
                out.write((byte[]) parts[i + 1]);
                out.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static void keysAndDates() {
        check(Importer.key(BASE + "-main.jpg").equals(KEY));
        check(Importer.key(BASE + "-overlay (1).PNG").equals(KEY));
        check(Importer.key(ID + ".mp4").equals(KEY));
        check(Importer.key("folder/2024-03-16_xYz123-main.jpg").equals("xyz123"));
        check(Importer.key("folder/2024-03-16_trip.jpg").equals("2024-03-16_trip"));
        check(MemoryDates.utc("2024-03-15 18:22:07 UTC") == T);
        check(MemoryDates.utc("2024-03-15T19:22:07+01:00") == T);
        check(MemoryDates.utc("2024-03-15T18:22:07.001Z") == T + 1);
        check(MemoryDates.utc("2024-02-30 18:22:07 UTC") == 0);
        check(MemoryDates.fromName("2024-02-30_trip.jpg") == 0);
        check(MemoryDates.fromName(BASE + "-main.jpg") == DAY);
        check(MemoryDates.fromName("IMG_20240316_001234.jpg") == DAY);
        check(MemoryDates.fromName("Snapchat-16784523123.jpg") == 0);
    }

    private static void nestedAndHistory() throws Exception {
        Sink sink = new Sink();
        ImportStream session = new ImportStream(sink);
        byte[] inner = zip("memories/" + BASE + "-main.jpg", JPG,
                "memories/" + BASE + "-overlay.png", PNG);
        session.add("mydata~1-2.zip", data(zip("root/misc/index.html", bytes("ignored"),
                "other.json", bytes("invalid"), "mydata~3.zip", inner)));
        session.add("mydata~1.zip", data(zip("json/memories_history.json", bytes("\ufeff" + JSON))));
        session.finish();
        check(sink.issues.isEmpty());
        check(sink.files.size() == 2);
        check(Arrays.equals(sink.files.get(BASE + "-main.jpg"), JPG));
        check(Arrays.equals(sink.files.get(BASE + "-overlay.png"), PNG));
        check(sink.dates.size() == 1 && sink.dates.get(KEY) == T);
        for (String file : sink.files.keySet()) {
            check(sink.days.get(file) == DAY);
            check(sink.dates.get(Importer.key(file)) == T);
        }
        Sink history = new Sink();
        ImportStream only = new ImportStream(history);
        only.add("memories_history.json", data(JSON));
        only.finish();
        check(history.files.isEmpty() && history.dates.get(KEY) == T);
        check(history.issues.toString().contains("History only"));
        Sink noId = new Sink();
        ImportStream modern = new ImportStream(noId);
        modern.add("memories_history.json", data(JSON.replaceFirst("https[^\"]*", "")));
        modern.add("other.jpg", data(JPG));
        modern.finish();
        check(noId.dates.isEmpty() && noId.days.get("other.jpg") == 0);
        check(noId.issues.toString().contains("no matching ID"));
    }

    private static void variants() throws Exception {
        Sink sink = new Sink();
        ImportStream session = new ImportStream(sink);
        String stamp = "\"Date\":\"2024-03-15 18:22:07 UTC\"";
        session.add("copy.json", data("[{" + stamp + ",\"filename\":\"nested/My%20File.jpeg\"},"
                + "{\"media_id\":\"xYz-34\"," + stamp + "},{\"Media Download URL\":"
                + "\"https://example.invalid/a?mid=xyz%2B12\"," + stamp + "},"
                + "{\"Download Link\":\"https://example.invalid/path/another.mp4?t=secret\"," + stamp + "},"
                + "{\"Download Link\":\"https://example.invalid/?sid=secret&uid=secret\"," + stamp + "}]"));
        check(sink.dates.size() == 4 && sink.dates.get("xyz-34") == T);
        check(sink.dates.get("my%20file") == T && sink.dates.get("xyz+12") == T);
        check(sink.dates.get("another") == T);
        session.add("fake.mp4", data(JPG));
        session.add("p", data(PNG));
        session.add("test.webp", data("RIFF1234WEBP"));
        session.add("test.heic", data("1234ftypheic"));
        session.add("test.mp4", data("1234ftypisom"));
        session.add("test.mov", data("1234ftypqt  "));
        check(sink.types.size() == 6);
        check(sink.types.get("fake.jpg").equals("image/jpeg"));
        check(sink.types.get("p.png").equals("image/png"));
        check(sink.types.get("test.webp").equals("image/webp"));
        check(sink.types.get("test.heic").equals("image/heic"));
        check(sink.types.get("test.mp4").equals("video/mp4"));
        check(sink.types.get("test.mov").equals("video/quicktime"));
    }

    private static void invalidAndLimits() throws Exception {
        Sink sink = new Sink();
        ImportStream session = new ImportStream(sink);
        session.add("unrelated.jpg", data("not a photo"));
        session.add("invalid.json", data("{\"Saved Media\":["));
        session.add("unsafe.zip", data(zip("path/../bad.jpg", JPG)));
        session.add("deep.zip", data(zip("a.zip", zip("b.zip", zip("c.zip", zip("too.jpg", JPG))))));
        session.add("large.zip", data(zip("unrelated.bin", new byte[6 * 1024 * 1024])));
        char[] huge = new char[70000];
        Arrays.fill(huge, 'x');
        session.add("large.json", data("{\"field\":\"" + new String(huge) + "\"}"));
        session.add("truncated.zip", data(Arrays.copyOf(zip("bad.jpg", JPG), 41)));
        check(sink.files.isEmpty() && sink.issues.size() >= 7);
        check(sink.issues.toString().contains("expansion"));
        session.add("safe.jpg", data(JPG));
        check(sink.files.size() == 1);
        Sink stopping = new Sink() {
            @Override public void media(String name, String mime, long t, InputStream in) throws Exception {
                cancel = true;
                super.media(name, mime, t, in);
            }
        };
        try {
            new ImportStream(stopping).add("safe.jpg", data(JPG));
            throw new AssertionError("Cancellation ignored");
        } catch (CancellationException expected) { }
        Sink storage = new Sink() {
            @Override public void date(String key, long t) throws Exception { throw new IOException("database"); }
        };
        try {
            new ImportStream(storage).add("history.json", data(JSON));
            throw new AssertionError("Storage error masked");
        } catch (IOException expected) {
            check("database".equals(expected.getMessage()));
        }
    }

    public static void main(String[] args) throws Exception {
        keysAndDates();
        nestedAndHistory();
        variants();
        invalidAndLimits();
        System.out.println("Import tests passed");
    }
}
