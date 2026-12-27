package free.rewind;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLUtils;
import android.os.SystemClock;
import android.view.Surface;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;

import static android.opengl.EGL14.*;
import static android.opengl.GLES20.*;

/** Synchronous, silent 9:16 AVC movie. Call from one background thread. */
final class Recap {
    private Recap() {}
    private static final int W = 720, H = 1280, FPS = 24, LIMIT = 12;
    private static final int COVER = 42, HOLD = 44, DISSOLVE = 9;

    static final class Shot {
        final File file;
        final String mime;
        final long time;

        Shot(File file, String mime, long time) {
            this.file = file;
            this.mime = mime;
            this.time = time;
        }
    }

    interface Progress {
        boolean cancelled();
        void update(int done, int total);
    }

    private static void check(Progress progress) {
        if (progress.cancelled() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Recap cancelled");
        }
    }

    // Start at both ends of the year and fill the biggest gaps first.
    // A weekend burst of photos should not crowd out the other months.
    static List<Shot> select(List<Shot> items) {
        List<Shot> sorted = new ArrayList<>(items);
        sorted.sort(Comparator.comparingLong(s -> s.time));
        if (sorted.size() <= LIMIT) return sorted;
        int n = sorted.size();
        boolean[] included = new boolean[n];
        included[0] = included[n - 1] = true;
        for (int count = 2; count < LIMIT; count++) {
            int best = -1, left = 0, bestGap = 0;
            long bestDistance = -1;
            for (int right = 1; right < n; right++) {
                if (!included[right]) continue;
                for (int i = left + 1; i < right; i++) {
                    long t = sorted.get(i).time;
                    long distance = Math.min(t - sorted.get(left).time, sorted.get(right).time - t);
                    int gap = Math.min(i - left, right - i);
                    if (distance > bestDistance || distance == bestDistance && gap > bestGap) {
                        best = i;
                        bestDistance = distance;
                        bestGap = gap;
                    }
                }
                left = right;
            }
            included[best] = true;
        }
        List<Shot> result = new ArrayList<>(LIMIT);
        for (int i = 0; i < n; i++) if (included[i]) result.add(sorted.get(i));
        return result;
    }

    static void create(List<Shot> items, String title, File out, Progress progress) throws Exception {
        check(progress);
        List<Shot> shots = select(items);
        if (shots.isEmpty()) throw new IOException("No photos or videos for this recap");
        int total = COVER + HOLD * shots.size() + 1;
        progress.update(0, total);
        // Keep any earlier movie intact until the new MP4 has a final index.
        File temp = File.createTempFile("recap-", ".part", out.getAbsoluteFile().getParentFile());
        try {
            try (Encoder encoder = new Encoder(progress)) {
                encoder.open(temp);
                compose(shots, title, progress, encoder);
                encoder.finish();
            }
            check(progress);
            if (!temp.renameTo(out)) throw new IOException("Couldn't save the finished recap");
        } finally {
            temp.delete();
        }
        progress.update(total, total);
    }

    interface Frames {
        void put(Bitmap bitmap, int number) throws Exception;
    }

    /** The compositor can also be exercised with an in-memory frame consumer. */
    static void compose(List<Shot> shots, String title, Progress progress, Frames sink) throws Exception {
        int frame = 0, total = COVER + shots.size() * HOLD + 1;
        Layout page = new Layout();
        try {
            for (int i = 0; i < shots.size(); i++) {
                check(progress);
                Shot shot = shots.get(i);
                Bitmap photo;
                try {
                    photo = MediaArt.load(shot.file, shot.mime, 1440);
                } catch (IOException | RuntimeException unreadable) {
                    // An unavailable poster or damaged file needn't spoil the movie.
                    continue;
                }
                try {
                    check(progress);
                    page.prepare(photo, shot.time, title);
                    int start = frame == 0 ? -COVER : 0;
                    for (int tick = start; tick < HOLD; tick++) {
                        check(progress);
                        if (tick < 0) page.cover(photo, (tick + COVER) / (COVER - 1f));
                        else page.still(photo, tick, i, shots.size());
                        if (tick == -1 || tick == HOLD - 1) page.remember();
                        sink.put(page.frame, frame++);
                        if (frame % 5 == 0) progress.update(frame, total);
                    }
                } finally {
                    photo.recycle();
                }
            }
            if (frame == 0) throw new IOException("No readable previews for this recap");
        } finally {
            page.close();
        }
    }

    private static final class Layout {
        static final int PAPER = 0xfff8f6f0, PINE = 0xff152f27, BUTTER = 0xffffe17a, CORAL = 0xfffe7656;
        final Bitmap frame = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        final Bitmap last = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        final Bitmap ambient = Bitmap.createBitmap(10, 16, Bitmap.Config.ARGB_8888);
        final Canvas canvas = new Canvas(frame), previous = new Canvas(last), tiny = new Canvas(ambient);
        final RectF screen = new RectF(0, 0, W, H), bounds = new RectF();
        final Paint image = new Paint(Paint.FILTER_BITMAP_FLAG);
        final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint title = text("serif", Typeface.BOLD_ITALIC, 116, PINE);
        final Paint day = text("serif", Typeface.ITALIC, 66, PAPER);
        final Paint label = text("sans-serif-medium", Typeface.NORMAL, 24, PINE);
        final Paint year = text("sans-serif-medium", Typeface.NORMAL, 29, BUTTER);
        final Paint shade = new Paint();
        final Path rewind = new Path();
        String heading, date, yyyy;

        Layout() {
            label.setLetterSpacing(0.18f);
            year.setLetterSpacing(0.08f);
            for (int x = 57; x <= 74; x += 17) {
                rewind.moveTo(x, 99);
                rewind.lineTo(x + 18, 86);
                rewind.lineTo(x + 18, 112);
                rewind.close();
            }
            shade.setShader(new LinearGradient(0, 865, 0, H, 0x00101e19, 0xe0101e19, Shader.TileMode.CLAMP));
        }

        private static Paint text(String family, int style, float size, int color) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
            p.setTypeface(Typeface.create(family, style));
            p.setTextSize(size);
            p.setColor(color);
            return p;
        }

        void prepare(Bitmap photo, long time, String name) {
            heading = name == null || name.trim().isEmpty() ? "Rewind" : name.trim();
            title.setTextSize(116);
            if (title.measureText(heading) > 608) title.setTextSize(116 * 608 / title.measureText(heading));
            Instant instant = Instant.ofEpochMilli(time);
            ZoneOffset zone = ZoneOffset.UTC;
            date = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH).withZone(zone).format(instant);
            yyyy = DateTimeFormatter.ofPattern("uuuu", Locale.ENGLISH).withZone(zone).format(instant);
            tiny.drawColor(PINE);
            tiny.drawBitmap(photo, null, new RectF(0, 0, ambient.getWidth(), ambient.getHeight()), image);
        }

        // Crop within the photo window only. All print stays motionless.
        void photograph(Bitmap photo, float left, float top, float right, float bottom, float zoom) {
            float scale = zoom * Math.max((right - left) / photo.getWidth(), (bottom - top) / photo.getHeight());
            float w = photo.getWidth() * scale, h = photo.getHeight() * scale;
            float x = (right + left - w) * .5f, y = (bottom + top - h) * .5f;
            bounds.set(x, y, x + w, y + h);
            canvas.save();
            canvas.clipRect(left, top, right, bottom);
            canvas.drawBitmap(photo, null, bounds, image);
            canvas.restore();
        }

        void cover(Bitmap photo, float t) {
            canvas.drawColor(PAPER);
            ink.setColor(BUTTER);
            canvas.drawCircle(76, 99, 33, ink);
            ink.setColor(PINE);
            canvas.drawPath(rewind, ink);
            canvas.drawText("REWIND", 132, 108, label);
            canvas.drawRect(343, 98, 672, 100, ink);
            photograph(photo, 48, 175, 672, 958, 1.06f - .06f * ease(t));
            ink.setColor(CORAL);
            canvas.save();
            canvas.translate(600, 958);
            for (int i = 0; i < 6; i++) {
                canvas.drawRoundRect(-6, -57, 6, 57, 6, 6, ink);
                canvas.rotate(30);
            }
            canvas.restore();
            canvas.drawText(heading, 48, 1130, title);
            ink.setColor(PINE);
            canvas.drawRect(48, 1192, 672, 1194, ink);
        }

        void still(Bitmap photo, int tick, int slot, int count) {
            float t = ease(tick / (HOLD - 1f));
            float height = Math.min(H, W * (float) photo.getHeight() / photo.getWidth());
            if (height > H * .84f) height = H;
            canvas.drawBitmap(ambient, null, screen, image);
            canvas.drawColor(0x99152f27);
            photograph(photo, 0, (H - height) / 2, W, (H + height) / 2,
                    1 + .065f * (slot % 2 == 0 ? t : 1 - t));
            canvas.drawRect(screen, shade);
            canvas.drawText(date, 48, 1150, day);
            canvas.drawText(yyyy, 672 - year.measureText(yyyy), 1148, year);
            for (int i = 0; i < count; i++) {
                ink.setColor(i == slot ? CORAL : i < slot ? PAPER : 0x60f8f6f0);
                float step = (624 + 8) / (float) count;
                canvas.drawRoundRect(48 + i * step, 1194, 40 + (i + 1) * step, 1199, 2, 2, ink);
            }
            if (tick < DISSOLVE) {
                image.setAlpha(Math.round(255 * (1 - ease((tick + 1f) / DISSOLVE))));
                canvas.drawBitmap(last, null, screen, image);
                image.setAlpha(255);
            }
        }

        static float ease(float t) { return t * t * (3 - 2 * t); }
        void remember() { previous.drawBitmap(frame, null, screen, image); }
        void close() {
            frame.recycle();
            last.recycle();
            ambient.recycle();
        }
    }

    /**
     * A recordable Surface lets the codec own the RGB to YUV conversion,
     * including vendor-specific plane packing, row alignment and crop.
     */
    private static final class Encoder implements AutoCloseable, Frames {
        final Progress progress;
        final MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        final Window window = new Window();
        MediaCodec codec;
        MediaMuxer muxer;
        Surface input;
        int track = -1, samples = 0;

        Encoder(Progress progress) { this.progress = progress; }

        void open(File target) throws IOException {
            String avc = MediaFormat.MIMETYPE_VIDEO_AVC;
            MediaFormat format = MediaFormat.createVideoFormat(avc, W, H);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, 4_500_000);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            // Try in Android's preference order. Some vendors advertise an
            // AVC encoder that cannot configure portrait surfaces.
            Exception failure = null;
            for (MediaCodecInfo candidate : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (!candidate.isEncoder() || candidate.isAlias()
                        || !Arrays.asList(candidate.getSupportedTypes()).contains(avc)) continue;
                check(progress);
                try {
                    codec = MediaCodec.createByCodecName(candidate.getName());
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                    input = codec.createInputSurface();
                    codec.start();
                    break;
                } catch (IOException | RuntimeException e) {
                    failure = e;
                    releaseCodec();
                }
            }
            if (codec == null) throw new IOException("No compatible H.264 video encoder", failure);
            window.open(input);
            muxer = new MediaMuxer(target.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        }

        @Override public void put(Bitmap bitmap, int number) throws IOException {
            drain(false);
            window.draw(bitmap, number * 1_000_000_000L / FPS);
        }

        void finish() throws IOException {
            codec.signalEndOfInputStream();
            drain(true);
            if (samples == 0) throw new IOException("Video encoder returned no frames");
            muxer.stop();
        }

        private void drain(boolean end) throws IOException {
            long lastOutput = SystemClock.elapsedRealtime();
            for (;;) {
                check(progress);
                int index = codec.dequeueOutputBuffer(info, end ? 20_000 : 0);
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end) return;
                    if (SystemClock.elapsedRealtime() - lastOutput > 30_000)
                        throw new IOException("Video encoder timed out");
                } else if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (track != -1) throw new IOException("Unexpected encoder format change");
                    track = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                } else if (index >= 0) {
                    try {
                        if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            ByteBuffer data = codec.getOutputBuffer(index);
                            if (track < 0 || data == null) throw new IOException("Incomplete video data");
                            data.position(info.offset);
                            data.limit(info.offset + info.size);
                            muxer.writeSampleData(track, data, info);
                            samples++;
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false);
                    }
                    lastOutput = SystemClock.elapsedRealtime();
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
                }
            }
        }

        void releaseCodec() {
            if (input != null) input.release();
            if (codec != null) codec.release();
            input = null;
            codec = null;
        }

        @Override public void close() {
            try {
                window.close();
                releaseCodec();
            } finally {
                if (muxer != null) muxer.release();
            }
        }
    }

    /** Upload one reusable ARGB bitmap and timestamp every swap independently of wall time. */
    private static final class Window {
        EGLDisplay display = EGL_NO_DISPLAY;
        EGLContext context = EGL_NO_CONTEXT;
        EGLSurface surface = EGL_NO_SURFACE;
        final FloatBuffer quad = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();

        void open(Surface input) throws IOException {
            display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
            int[] version = new int[2];
            require(display != EGL_NO_DISPLAY && eglInitialize(display, version, 0, version, 1));
            int[] attributes = {
                    EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
                    EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
                    EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL_NONE
            };
            EGLConfig[] configs = new EGLConfig[1];
            int[] count = new int[1];
            require(eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0);
            context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT,
                    new int[]{EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE}, 0);
            require(context != EGL_NO_CONTEXT);
            surface = eglCreateWindowSurface(display, configs[0], input, new int[]{EGL_NONE}, 0);
            require(surface != EGL_NO_SURFACE && eglMakeCurrent(display, surface, surface, context));

            int program = glCreateProgram();
            glAttachShader(program, shader(GL_VERTEX_SHADER,
                    "attribute vec2 p; varying vec2 uv; void main(){"
                    + "gl_Position=vec4(p,0.0,1.0); uv=p*vec2(0.5,-0.5)+vec2(0.5);}"));
            glAttachShader(program, shader(GL_FRAGMENT_SHADER,
                    "precision mediump float; varying vec2 uv; uniform sampler2D frame;"
                    + "void main(){gl_FragColor=texture2D(frame,uv);}"));
            glBindAttribLocation(program, 0, "p");
            glLinkProgram(program);
            glGetProgramiv(program, GL_LINK_STATUS, count, 0);
            if (count[0] == 0) throw new IOException(glGetProgramInfoLog(program));
            glUseProgram(program);
            glUniform1i(glGetUniformLocation(program, "frame"), 0);
            quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).rewind();
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, quad);
            glViewport(0, 0, W, H);
            int[] texture = new int[1];
            glGenTextures(1, texture, 0);
            glBindTexture(GL_TEXTURE_2D, texture[0]);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, W, H, 0, GL_RGBA, GL_UNSIGNED_BYTE, null);
            checkGl();
        }

        private static int shader(int type, String source) throws IOException {
            int shader = glCreateShader(type);
            glShaderSource(shader, source);
            glCompileShader(shader);
            int[] status = new int[1];
            glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0);
            if (status[0] == 0) throw new IOException(glGetShaderInfoLog(shader));
            return shader;
        }

        void draw(Bitmap frame, long nanos) throws IOException {
            GLUtils.texSubImage2D(GL_TEXTURE_2D, 0, 0, 0, frame);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            checkGl();
            require(EGLExt.eglPresentationTimeANDROID(display, surface, nanos));
            require(eglSwapBuffers(display, surface));
        }

        static void checkGl() throws IOException {
            int error = glGetError();
            if (error != GL_NO_ERROR) throw new IOException("Video rendering error " + error);
        }

        static void require(boolean ok) throws IOException {
            if (!ok) throw new IOException("Video surface error " + GLUtils.getEGLErrorString(eglGetError()));
        }

        void close() {
            if (display == EGL_NO_DISPLAY) return;
            // All GL objects belong only to this private context.
            eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
            eglReleaseThread();
            eglTerminate(display);
        }
    }
}
