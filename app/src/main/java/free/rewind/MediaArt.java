package free.rewind;

import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.media.MediaMetadataRetriever;
import android.util.Size;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** Decodes an owned, software bitmap for either a gallery cell or a recap frame. */
final class MediaArt {
    private MediaArt() {}

    static Bitmap load(File file, String mime, int maxEdge) throws Exception {
        if (maxEdge < 1) throw new IllegalArgumentException("Invalid preview size");
        if (mime != null && mime.regionMatches(true, 0, "video/", 0, 6)) {
            return poster(file, maxEdge);
        }

        // ImageDecoder reads the file header and applies all EXIF orientations,
        // including reflected images. The reported size is already oriented.
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, src) -> {
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
            Size size = info.getSize();
            int width = size.getWidth(), height = size.getHeight();
            int edge = Math.max(width, height);
            if (edge > maxEdge) {
                float scale = maxEdge / (float) edge;
                decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
                        Math.max(1, Math.round(height * scale)));
            }
        });
    }

    private static Bitmap poster(File file, int edge) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(input.getFD());
            // The retriever handles the rotation metadata. A square bounding
            // box keeps the result aspect-correct in either orientation.
            int option = MediaMetadataRetriever.OPTION_CLOSEST_SYNC;
            Bitmap frame = retriever.getScaledFrameAtTime(-1, option, edge, edge);
            if (frame == null) frame = retriever.getScaledFrameAtTime(0, option, edge, edge);
            if (frame == null) throw new IOException("No readable video frame");
            return frame;
        }
    }
}
