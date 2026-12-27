package free.rewind;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.OpenableColumns;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;

/** Reads only the documents explicitly granted through Android's picker. */
final class Importer {
    private Importer() {}

    interface Sink {
        boolean cancelled();
        void progress(String description);
        void media(String name, String mime, long timestamp, InputStream data) throws Exception;
        void date(String key, long timestamp) throws Exception;
        void skipped(String reason);
    }

    static String key(String fileName) { return MemoryDates.key(fileName); }

    static void check(Sink sink) {
        if (sink.cancelled() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    static void run(Context ctx, List<Uri> inputs, Sink sink) throws Exception {
        ContentResolver resolver = ctx.getContentResolver();
        ImportStream session = new ImportStream(sink);
        try {
            for (Uri uri : inputs) {
                check(sink);
                if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
                    sink.skipped("Choose a local file with the Android file picker.");
                    continue;
                }
                String name = displayName(resolver, uri);
                InputStream in;
                try {
                    in = resolver.openInputStream(uri);
                } catch (IOException | RuntimeException e) {
                    in = null;
                }
                if (in == null) {
                    sink.skipped("Cannot open a selected file. Download it locally and select it again.");
                    continue;
                }
                try (InputStream stream = new BufferedInputStream(in, 65536)) {
                    session.add(name, stream);
                }
            }
            session.finish();
        } catch (CancellationException e) {
            if (!sink.cancelled() && !Thread.currentThread().isInterrupted()) throw e;
        }
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String value = c.getString(0);
                if (value != null && !value.trim().isEmpty()) return value;
            }
        } catch (RuntimeException ignored) {
            // Some providers allow opening a stream but do not support OpenableColumns.
        }
        String value = uri.getLastPathSegment();
        return value == null ? "Memory" : value.substring(value.lastIndexOf(':') + 1);
    }

    /** Iterative traversal using tree-scoped child URIs. Never treat document IDs as paths. */
    static List<Uri> scanTree(Context ctx, Uri tree, Sink sink) throws Exception {
        ArrayList<Uri> files = new ArrayList<>();
        if (tree == null || !ContentResolver.SCHEME_CONTENT.equals(tree.getScheme())
                || !DocumentsContract.isTreeUri(tree)) {
            sink.skipped("Choose the folder that contains your downloaded Memories.");
            return files;
        }
        sink.progress("Looking for photos and videos…");
        ContentResolver resolver = ctx.getContentResolver();
        ArrayDeque<String> queue = new ArrayDeque<>();
        HashSet<String> dirs = new HashSet<>();
        String root = DocumentsContract.getTreeDocumentId(tree);
        queue.add(root);
        dirs.add(root);
        int examined = 0;
        long pathCharacters = 0;
        String[] columns = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE};
        while (!queue.isEmpty() && !sink.cancelled()) {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, queue.remove());
            try (Cursor c = resolver.query(children, columns, null, null, null)) {
                if (c == null) {
                    sink.skipped("Could not list a folder. Check access and try again.");
                    continue;
                }
                int doc = c.getColumnIndexOrThrow(columns[0]);
                int title = c.getColumnIndexOrThrow(columns[1]);
                int type = c.getColumnIndexOrThrow(columns[2]);
                while (c.moveToNext() && !sink.cancelled()) {
                    if (++examined > 150000 || dirs.size() > 8192 || pathCharacters > 12000000L) {
                        sink.skipped("Large folder. Import any remaining subfolders separately.");
                        return files;
                    }
                    if ((examined & 511) == 0) sink.progress("Found " + files.size() + " files…");
                    String id = c.getString(doc);
                    String name = c.getString(title);
                    String mime = c.getString(type);
                    if (id == null || id.isEmpty() || id.length() > 4096 || name == null ||
                            name.startsWith(".") || "__MACOSX".equals(name)) continue;
                    if (Document.MIME_TYPE_DIR.equals(mime)) {
                        if (dirs.add(id)) {
                            queue.add(id);
                            pathCharacters += id.length();
                        }
                    } else if (ImportStream.candidate(name.toLowerCase(Locale.ROOT)) ||
                            "application/zip".equals(mime) || ImportStream.mediaMime(mime)) {
                        Uri file = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                        files.add(file);
                        pathCharacters += file.toString().length();
                    }
                }
            } catch (RuntimeException e) {
                sink.skipped("Could not read one folder. Select its files directly.");
            }
        }
        return files;
    }
}
