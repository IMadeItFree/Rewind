package free.rewind;

import android.graphics.Bitmap;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowStatFs;

import static org.junit.Assert.*;

/**
 * Compile alongside the app sources with android.jar (API 35), JUnit 4.13.2 and
 * Robolectric 4.14.1. Run org.junit.runner.JUnitCore free.rewind.IntegrationTest
 * with JVM flag --add-opens=java.base/java.io=ALL-UNNAMED on JDK 21.
 * Each test uses a disposable app directory, native SQLite and PNG codecs.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33, 35}, manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class IntegrationTest {
    private Archive archive;
    private Archive.Incoming sink;
    private boolean cancelled;

    @Before public void open() {
        archive = new Archive(RuntimeEnvironment.getApplication());
        ShadowStatFs.registerStats(archive.mediaDir, 1000000, 999999, 999998);
        sink = archive.new Incoming(new Archive.Status() {
            public boolean cancelled() { return cancelled; }
            public void progress(String message) {}
        });
    }

    @After public void close() {
        archive.vault.lock();
        archive.close();
    }

    private static byte[] image(int color) {
        Bitmap bitmap = Bitmap.createBitmap(12, 8, Bitmap.Config.ARGB_8888);
        try {
            bitmap.eraseColor(0xff005500 | color);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes));
            return bytes.toByteArray();
        } finally {
            bitmap.recycle();
        }
    }

    private void add(String name, long time, int color) throws Exception {
        sink.media(name, "image/png", time, new ByteArrayInputStream(image(color)));
    }

    private JSONArray rows(String key, Object value) throws Exception {
        return archive.page(new JSONObject().put(key, value)).getJSONArray("items");
    }

    // Robolectric 4.14.1 cannot decode ImageDecoder file descriptors at API 35.
    // Seed a real PNG in that cache there and exercise the full preview path on 33.
    private void cachePreview(Archive.Item item) throws Exception {
        if (Build.VERSION.SDK_INT == 35) {
            Files.write(archive.thumb(item.digest).toPath(), image(5));
        }
        assertTrue(archive.preview(item.id, false, false).length > 0);
    }

    @Test public void protectLockReopenRestoreAndRemove() throws Exception {
        byte[] bytes = image(5);
        File original = new File(archive.app.getFilesDir(), "original.png");
        Files.write(original.toPath(), bytes);
        try (FileInputStream input = new FileInputStream(original)) {
            sink.media(original.getName(), "image/png", Archive.start(2019), input);
        }
        assertEquals(sink.issues.toString(), 1, sink.added);
        Archive.Item item = archive.get(1);
        File plain = archive.path(item.digest, false);
        File secure = archive.path(item.digest, true);
        File thumb = archive.thumb(item.digest);
        archive.change(new JSONObject().put("id", 1).put("star", true)
                .put("album", "Trips").put("note", "Morning walk"));
        cachePreview(item);
        assertTrue(thumb.isFile());
        assertThrows(IOException.class, () -> archive.protect(1, true));
        assertArrayEquals(bytes, Files.readAllBytes(plain.toPath()));

        archive.vault.setup("test only".toCharArray());
        archive.protect(1, true);
        assertFalse(plain.exists());
        assertFalse(thumb.exists());
        assertTrue(secure.isFile());
        assertTrue(archive.get(1).safe);
        assertEquals(0, archive.summary().getLong("total"));
        assertEquals(0, archive.summary().getJSONArray("albums").length());
        assertEquals(0, rows("q", "Morning").length());
        assertTrue(archive.shots(2019).isEmpty());
        assertEquals(1, rows("priv", true).length());
        assertThrows(IOException.class, () -> archive.preview(1, false, false));
        File decrypted = archive.viewFile(archive.get(1));
        assertArrayEquals(bytes, Files.readAllBytes(decrypted.toPath()));
        assertTrue(decrypted.delete());
        if (Build.VERSION.SDK_INT != 35) assertTrue(archive.preview(1, false, true).length > 0);
        assertFalse(thumb.exists());
        assertEquals(0, Archive.ls(archive.tempDir).length);

        close();
        open();
        archive.recover();
        assertTrue(archive.vault.configured());
        assertFalse(archive.vault.unlocked());
        assertThrows(IOException.class, () -> archive.get(1));
        assertThrows(IOException.class, () -> rows("priv", true));
        assertThrows(IOException.class, () -> archive.remove(1));
        assertThrows(IOException.class, () -> archive.preview(1, true, true));
        add("duplicate.png", 0, 5);
        assertEquals(1, sink.dupes);
        assertFalse(plain.exists());
        assertTrue(archive.vault.unlock("test only".toCharArray()));
        archive.protect(1, false);
        assertArrayEquals(bytes, Files.readAllBytes(plain.toPath()));
        assertFalse(secure.exists());
        assertFalse(archive.get(1).safe);
        assertTrue(archive.get(1).star);
        assertEquals("Morning walk", archive.get(1).note);
        assertEquals(1, archive.shots(2019).size());
        cachePreview(archive.get(1));
        archive.remove(1);
        assertFalse(plain.exists());
        assertFalse(thumb.exists());
        assertEquals(0, archive.summary().getLong("total"));
        assertArrayEquals(bytes, Files.readAllBytes(original.toPath()));
    }

    @Test public void reconcileInterruptedCopiesAndCancelledImport() throws Exception {
        add("photo.png", Archive.start(2020), 10);
        add("private.png", Archive.start(2018), 11);
        archive.vault.setup("test only".toCharArray());
        archive.protect(2, true);
        String first = archive.get(1).digest;
        String second = archive.get(2).digest;
        String orphan = Archive.reference("orphan");
        File[] discard = {
                archive.path(first, true), archive.path(second, false),
                archive.path(orphan, true), archive.path(orphan, false),
                archive.thumb(orphan), archive.thumb(second),
                new File(archive.app.getFilesDir(), ".rewind-key.part"),
                new File(archive.mediaDir, "ingest123.part"),
                new File(archive.tempDir, "view.tmp"),
                new File(archive.thumbs, "preview123.part")
        };
        for (File f : discard) assertTrue(f.createNewFile());
        File unrelated = new File(archive.app.getFilesDir(), "keep.part");
        assertTrue(unrelated.createNewFile());
        cachePreview(archive.get(1));
        archive.vault.lock();
        archive.recover();
        archive.recover();
        for (File f : discard) assertFalse(f.getName(), f.exists());
        assertTrue(archive.thumb(first).isFile());
        assertTrue(archive.path(first, false).isFile());
        assertTrue(archive.path(second, true).isFile());
        assertTrue(unrelated.isFile());

        ByteArrayInputStream interrupted = new ByteArrayInputStream(image(32)) {
            @Override public synchronized int read(byte[] bytes, int offset, int length) {
                cancelled = true;
                return super.read(bytes, offset, length);
            }
        };
        assertThrows(InterruptedIOException.class,
                () -> sink.media("cancel.png", "image/png", 0, interrupted));
        assertEquals(2, Archive.ls(archive.mediaDir).length);
        assertTrue(archive.vault.unlock("test only".toCharArray()));
        archive.remove(2);
        assertFalse(archive.path(second, true).exists());
        assertEquals(0, rows("priv", true).length());
        assertEquals(1, archive.summary().getInt("total"));
    }

    @Test public void metadataBeforeAndAfterMediaPreservesManualEdits() throws Exception {
        long last = Archive.start(2020) - 1;
        long next = Archive.start(2020);
        sink.date("sunset", last);
        add("sunset-main.png", next, 1);
        add("trail-main.png", 0, 2);
        assertEquals(last, archive.get(1).t);
        assertEquals(3, archive.get(1).source);
        assertEquals(1, rows("filter", "undated").length());
        assertEquals(0, rows("year", 1970).length());
        assertTrue(archive.shots(1970).isEmpty());

        sink.date("trail", next);
        assertEquals(1, sink.repaired);
        assertEquals(1, rows("year", 2019).length());
        assertEquals(1, rows("year", 2020).length());
        assertEquals(2, rows("filter", "photo").length());
        assertEquals(2, rows("ascending", false).getJSONObject(0).getInt("id"));
        assertEquals(1, rows("ascending", true).getJSONObject(0).getInt("id"));
        sink.date("trail", last); // conflicting history should not guess a timestamp
        assertEquals(0, archive.get(2).t);
        assertEquals(0, archive.get(2).source);
        archive.change(new JSONObject().put("id", 1).put("t", next)
                .put("album", "  Summer  ").put("star", true).put("note", "  100% FUN  "));
        sink.date("sunset", last);
        add("sunset-main.png", last, 1);
        assertEquals(1, sink.report().getInt("duplicates"));
        assertEquals(4, archive.get(1).source);
        assertEquals(next, archive.get(1).t);
        assertEquals("100% FUN", archive.get(1).note);
        assertEquals(1, rows("album", "Summer").length());
        assertEquals(1, rows("q", "% fun").length());
        assertEquals(0, rows("q", "' OR 1=1").length());
        assertEquals(1, rows("filter", "star").length());
        assertEquals(1, archive.summary().getInt("stars"));
        assertEquals(1, archive.summary().getInt("undated"));
        assertThrows(IOException.class, () ->
                archive.change(new JSONObject().put("id", 1).put("star", false).put("t", -1)));
        assertTrue(archive.get(1).star);
    }

    @Test public void anniversaryExcludesThisYearAndUndated() throws Exception {
        LocalDate now = LocalDate.now();
        // A past leap year also works on February 29.
        add("then.png", now.withYear(2000).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), 1);
        add("now.png", now.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), 2);
        add("unknown.png", 0, 3);
        assertEquals(1, archive.summary().getInt("todayCount"));
        assertEquals(1, archive.summary().getInt("today"));
        assertEquals(1, rows("filter", "today").length());
        assertEquals(1, rows("filter", "today").getJSONObject(0).getInt("id"));
    }

    @Test public void paginationAndRecapKeepChronologyAndSkipOverlays() throws Exception {
        long start = Archive.start(2017);
        for (int i = 0; i < 61; ++i) add("picture" + i + ".png", start + i, i);
        add("picture60-overlay.png", start + 62, 62);
        JSONObject first = archive.page(new JSONObject());
        assertTrue(first.getBoolean("more"));
        assertEquals(60, first.getJSONArray("items").length());
        assertEquals(3, first.getJSONArray("items").getJSONObject(59).getInt("id"));
        JSONObject rest = archive.page(new JSONObject().put("offset", 60));
        assertFalse(rest.getBoolean("more"));
        assertEquals(2, rest.getJSONArray("items").length());
        assertEquals(2, rest.getJSONArray("items").getJSONObject(0).getInt("id"));
        List<Recap.Shot> shots = archive.shots(2017);
        assertEquals(12, shots.size());
        assertEquals(start, shots.get(0).time);
        assertEquals(start + 60, shots.get(11).time);
        for (int i = 1; i < shots.size(); ++i) assertTrue(shots.get(i - 1).time < shots.get(i).time);
    }
}
