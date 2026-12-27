package free.rewind;

import static org.junit.Assert.*;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.media.ExifInterface;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** JVM tests for the actual bitmap compositor with Robolectric 4.14.1 and native Skia. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class RecapTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final class Progress implements Recap.Progress {
        int last;
        boolean stop;
        public boolean cancelled() { return stop; }
        public void update(int frame, int total) {
            assertTrue(frame >= last && frame <= total);
            last = frame;
        }
    }

    private File stripes(boolean rotated) throws Exception {
        File photo = temp.newFile();
        Bitmap pixels = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(pixels);
        canvas.drawColor(Color.RED);
        Paint paint = new Paint();
        paint.setColor(Color.BLUE);
        canvas.drawRect(400, 0, 800, 400, paint);
        try (FileOutputStream file = new FileOutputStream(photo)) {
            assertTrue(pixels.compress(Bitmap.CompressFormat.JPEG, 95, file));
        }
        pixels.recycle();
        if (rotated) {
            ExifInterface exif = new ExifInterface(photo.getPath());
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(ExifInterface.ORIENTATION_ROTATE_90));
            exif.saveAttributes();
        }
        return photo;
    }

    @Test public void samplesByDateAndHandlesTiedDates() {
        List<Recap.Shot> source = new ArrayList<>();
        for (int i = 0; i < 200; i++) source.add(new Recap.Shot(null, "", 7));
        List<Recap.Shot> sample = Recap.select(source);
        assertEquals(12, new HashSet<>(sample).size());
        assertSame(source.get(0), sample.get(0));
        assertSame(source.get(199), sample.get(11));
        source.add(new Recap.Shot(null, "", 200));
        source.add(new Recap.Shot(null, "", 100));
        source.add(new Recap.Shot(null, "", 0));
        sample = Recap.select(source);
        assertEquals(0, sample.get(0).time);
        assertEquals(100, sample.get(10).time);
        assertEquals(200, sample.get(11).time);
    }

    @Test public void rotatedJpegWithoutExtension() throws Exception {
        Bitmap image = MediaArt.load(stripes(true), "image/jpeg", 300);
        assertEquals(150, image.getWidth());
        assertEquals(300, image.getHeight());
        assertTrue(Color.red(image.getPixel(75, 75)) > 230);
        assertTrue(Color.blue(image.getPixel(75, 225)) > 230);
        image.recycle();
    }

    @Test public void framesRemainInOrderAndCorruptFileIsSkipped() throws Exception {
        List<Recap.Shot> shots = Arrays.asList(
                new Recap.Shot(temp.newFile(), "image/jpeg", 1),
                new Recap.Shot(stripes(true), "image/jpeg", 1704067200000L),
                new Recap.Shot(stripes(false), "image/jpeg", 1726401600000L));
        int[] seen = {0};
        Recap.compose(shots, "2024 in rewind", new Progress(), (bitmap, index) -> {
            assertEquals(seen[0]++, index);
            assertEquals(720, bitmap.getWidth());
            assertEquals(1280, bitmap.getHeight());
            if (index == 0) assertEquals(0xfff8f6f0, bitmap.getPixel(1, 1));
            if (index == 68) {
                assertTrue(Color.red(bitmap.getPixel(360, 275)) > 230);
                assertTrue(Color.blue(bitmap.getPixel(360, 800)) > 230);
            }
            if (index == 120) {
                assertTrue(Color.red(bitmap.getPixel(180, 640)) > 230);
                assertTrue(Color.blue(bitmap.getPixel(540, 640)) > 230);
            }
        });
        assertEquals(130, seen[0]);
    }

    @Test public void cancellationAndUnreadableInput() throws Exception {
        Progress progress = new Progress();
        Recap.Shot bad = new Recap.Shot(temp.newFile(), "image/jpeg", 0);
        assertThrows(IOException.class, () -> Recap.compose(Collections.singletonList(bad),
                "My 2024", progress, (bitmap, i) -> fail()));
        Recap.Shot valid = new Recap.Shot(stripes(false), "image/jpeg", 0);
        assertThrows(CancellationException.class, () -> Recap.compose(Collections.singletonList(valid),
                "My 2024", progress, (bitmap, i) -> {
                    assertEquals(0, i);
                    progress.stop = true;
                }));
    }

    @Test public void cancelledOrEmptyRebuildKeepsOldMovie() throws Exception {
        Progress progress = new Progress();
        File out = temp.newFile();
        byte[] before = {9, 8, 7};
        Files.write(out.toPath(), before);
        assertThrows(IOException.class, () -> Recap.create(Collections.emptyList(),
                "My 2024", out, progress));
        assertArrayEquals(before, Files.readAllBytes(out.toPath()));
        progress.stop = true;
        Recap.Shot shot = new Recap.Shot(temp.newFile(), "image/jpeg", 0);
        assertThrows(CancellationException.class, () -> Recap.create(Collections.singletonList(shot),
                "My 2024", out, progress));
        assertArrayEquals(before, Files.readAllBytes(out.toPath()));
    }
}
