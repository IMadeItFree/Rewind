package free.rewind;

import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * One pass, no extraction directory. Every decompressed byte, including ignored entries,
 * passes through a guarded stream. Archive names never become filesystem paths.
 */
final class ImportStream {
    private static final long MIB = 1024L * 1024;
    private static final long MAX_FILE = 2048L * MIB;
    private static final long MAX_BATCH = 256L * 1024 * MIB;
    private static final int MAX_DEPTH = 3;
    private static final int MAX_ENTRIES = 200000;
    private static final Pattern HISTORY = Pattern.compile(
            "memories(?:[_ -]history)?(?:[ _-]?\\(?[0-9]+\\)?)?\\.json");
    private static final Pattern UNSAFE = Pattern.compile("[\\p{Cc}\\p{Cf}<>:\"/\\\\|?*]");
    private static final String BAD_ZIP = "Unreadable or incomplete ZIP. Check the original and retry.";
    private static final String BAD_FILE = "Cannot read this file. Choose the original local copy.";
    private static final String EXPANSION = "Unusually large ZIP expansion. Import its media folder instead.";
    private static final String TOO_LARGE = "A file exceeded 2 GB. Import smaller files separately.";
    private final Importer.Sink sink;
    private final byte[] drain = new byte[32768];
    private final byte[] probe = new byte[96];
    private int entries, media, historyRows, dateKeys;
    private boolean historyFound;
    private long expanded, lastUpdate;
    private Gate original;
    private long expandedAtStart;

    ImportStream(Importer.Sink sink) { this.sink = sink; }

    void add(String selectedName, InputStream contents) throws Exception {
        Importer.check(sink);
        String name = cleanName(selectedName);
        original = new Gate(contents, null);
        expandedAtStart = expanded;
        try {
            item(name, original, 0);
        } catch (BadInput problem) {
            sink.skipped(problem.getMessage());
        }
    }

    void finish() {
        if (media == 0 && historyFound) {
            sink.skipped("History only. Download photos and videos from the export’s Memories page, then select them here.");
        } else if (media > 0 && historyRows > dateKeys) {
            sink.skipped("Some dates had no matching ID or filename. Only identifiable dates were used.");
        }
    }

    private void item(String name, Gate data, int depth) throws Exception {
        Importer.check(sink);
        long now = System.nanoTime();
        if (lastUpdate == 0 || now - lastUpdate > 300000000L) {
            sink.progress("Reading " + (name.length() > 48 ? name.substring(0, 45) + "…" : name));
            lastUpdate = now;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".json")) {
            data.limit = 128 * MIB;
            data.limitReason = "History file exceeds 128 MB.";
            historyFound = true;
            try {
                MemoryDates.Summary result = MemoryDates.read(data, sink);
                historyRows += result.rows;
                dateKeys += result.matchedKeys;
                if (result.rows == 0) sink.skipped("No Saved Media records in this JSON file.");
            } catch (MemoryDates.SaveFailed save) {
                throw save.failure;
            } catch (BadInput | CancellationException bad) {
                throw bad;
            } catch (IOException | IllegalStateException | NumberFormatException bad) {
                sink.skipped("Incomplete or invalid history. Select the original memories_history.json.");
            }
            return;
        }
        PushbackInputStream stream = new PushbackInputStream(data, probe.length);
        int n = 0;
        while (n < probe.length) {
            int got = stream.read(probe, n, probe.length - n);
            if (got == -1) break;
            n += got;
        }
        stream.unread(probe, 0, n);
        if (n >= 4 && probe[0] == 'P' && probe[1] == 'K' &&
                ((probe[2] == 3 && probe[3] == 4) || (probe[2] == 5 && probe[3] == 6))) {
            if (depth >= MAX_DEPTH) {
                sink.skipped("Nested ZIP too deep. Select the inner archive directly.");
                return;
            }
            archive(stream, data, depth + 1);
            return;
        }
        String mime = detect(n, lower);
        if (mime == null) {
            if (lower.endsWith(".zip")) sink.skipped(BAD_ZIP);
            else if (depth == 0 || candidate(lower)) sink.skipped("Unsupported or damaged media file.");
            return;
        }
        data.limit = MAX_FILE;
        data.limitReason = TOO_LARGE;
        String safeName = withExtension(name, mime);
        sink.media(safeName, mime, MemoryDates.fromName(safeName), stream);
        media++;
    }

    private void archive(InputStream source, Gate compressed, int depth) throws Exception {
        // Android's ZIP reader validates CRC at EOF. Drain every entry ourselves so that
        // getNextEntry() never silently inflates skipped bytes outside the limits.
        int count = 0;
        try (ZipInputStream zip = new ZipInputStream(source)) {
            for (;;) {
                Importer.check(sink);
                ZipEntry entry;
                try {
                    entry = zip.getNextEntry();
                } catch (BadInput bad) {
                    throw bad;
                } catch (IOException | IllegalArgumentException e) {
                    throw new BadInput(BAD_ZIP);
                }
                if (entry == null) break;
                count++;
                if (++entries > MAX_ENTRIES) throw new BadInput("Too many ZIP entries. Split the import.");
                String path = entry.getName().replace('\\', '/');
                Gate current = new Gate(zip, compressed);
                String name = cleanName(path);
                String lower = name.toLowerCase(Locale.ROOT);
                if (unsafePath(path)) {
                    sink.skipped("Skipped an unsafe ZIP path.");
                } else if (!entry.isDirectory() && !path.startsWith("__MACOSX/")
                        && !path.startsWith(".") && !path.contains("/.")) {
                    if (lower.equals("memories_history.html") || lower.equals("memories.html")) {
                        historyFound = true;
                    } else if (candidate(lower) || !name.contains(".")) {
                        item(name, current, depth);
                    }
                }
                while (current.read(drain) != -1) { /* including CRC and trailer */ }
            }
        }
        if (count == 0) sink.skipped("This ZIP is empty or not a complete export.");
    }

    private static boolean unsafePath(String path) {
        return path.isEmpty() || path.length() > 4096 || path.charAt(0) == '/' ||
                path.indexOf(0) >= 0 || path.startsWith("../") || path.contains("/../") ||
                path.endsWith("/..") || path.equals("..") ||
                (path.length() > 1 && path.charAt(1) == ':');
    }

    static boolean candidate(String lower) {
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                || lower.endsWith(".webp") || lower.endsWith(".heic") || lower.endsWith(".heif")
                || lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".zip")
                || HISTORY.matcher(lower).matches();
    }

    static boolean mediaMime(String mime) {
        return "image/jpeg".equals(mime) || "image/png".equals(mime) || "image/webp".equals(mime)
                || "image/heic".equals(mime) || "image/heif".equals(mime)
                || "video/mp4".equals(mime) || "video/quicktime".equals(mime);
    }

    private static String cleanName(String name) {
        int start = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1;
        String result = name.substring(Math.max(start, name.length() - 220)).trim();
        result = UNSAFE.matcher(result).replaceAll("_");
        int i = 0;
        while (i < result.length() && (result.charAt(i) == '.' || result.charAt(i) <= ' ')) i++;
        result = result.substring(i);
        return result.isEmpty() ? "Memory" : result;
    }

    private static String withExtension(String name, String mime) {
        String ext;
        switch (mime) {
            case "image/jpeg": ext = ".jpg"; break;
            case "image/png": ext = ".png"; break;
            case "image/heic": ext = ".heic"; break;
            case "image/heif": ext = ".heif"; break;
            case "image/webp": ext = ".webp"; break;
            case "video/quicktime": ext = ".mov"; break;
            default: ext = ".mp4"; break;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(ext) || (ext.equals(".jpg") && lower.endsWith(".jpeg"))) return name;
        int dot = name.lastIndexOf('.');
        return (dot > 0 ? name.substring(0, dot) : name) + ext;
    }

    // Detect the container, not just the extension. The viewer handles codec support.
    private String detect(int n, String lower) {
        if (n >= 4 && probe[0] == (byte) 0xff && probe[1] == (byte) 0xd8 &&
                probe[2] == (byte) 0xff) return "image/jpeg";
        if (n >= 24 && probe[0] == (byte) 0x89 && probe[1] == 'P' && probe[2] == 'N' &&
                probe[3] == 'G' && probe[4] == 13 && probe[5] == 10 && probe[6] == 26 &&
                probe[7] == 10 && probe[12] == 'I' && probe[13] == 'H' &&
                probe[14] == 'D' && probe[15] == 'R') return "image/png";
        if (n < 12) return null;
        String header = new String(probe, 0, n, StandardCharsets.ISO_8859_1);
        if (header.startsWith("RIFF") && header.startsWith("WEBP", 8)) return "image/webp";
        if (lower.endsWith(".mov") && (header.startsWith("moov", 4)
                || header.startsWith("mdat", 4) || header.startsWith("wide", 4))) return "video/quicktime";
        if (!header.startsWith("ftyp", 4)) return null;
        String brand = header.substring(8, 12);
        switch (brand) {
            case "heic": case "heix": case "hevc": case "hevx":
            case "heim": case "heis": case "hevm": case "hevs": return "image/heic";
            case "mif1": case "msf1": return lower.endsWith(".heic") ? "image/heic" : "image/heif";
            case "qt  ": return "video/quicktime";
            case "avif": case "avis": case "M4A ": case "M4B ": return null;
            case "mp41": case "mp42": case "avc1": case "M4V ": case "dash": return "video/mp4";
            default:
                if (brand.startsWith("iso") || lower.endsWith(".mp4")) return "video/mp4";
                return lower.endsWith(".mov") ? "video/quicktime" : null;
        }
    }

    private static final class BadInput extends IOException {
        private static final long serialVersionUID = 1L;
        BadInput(String message) { super(message); }
    }

    /** Non-owning stream. Distinguish source corruption from errors writing to app storage. */
    private final class Gate extends InputStream {
        final InputStream in;
        final Gate parent;
        final long start;
        long bytes;
        long limit = MAX_BATCH;
        String limitReason = "Input exceeds 256 GB. Import files in smaller groups.";
        private final byte[] one = new byte[1];

        Gate(InputStream in, Gate parent) {
            this.in = in;
            this.parent = parent;
            this.start = parent == null ? 0 : parent.bytes;
        }

        @Override public int read() throws IOException {
            return read(one, 0, 1) == -1 ? -1 : (one[0] & 0xff);
        }

        @Override public int read(byte[] buffer, int offset, int count) throws IOException {
            if (count == 0) return 0;
            Importer.check(sink);
            int n;
            try {
                n = in.read(buffer, offset, (int) Math.min(count, limit - bytes + 1));
            } catch (BadInput e) {
                throw e;
            } catch (IOException | SecurityException e) {
                throw new BadInput(parent == null ? BAD_FILE : BAD_ZIP);
            }
            if (n == -1) return -1;
            if (n <= 0) throw new BadInput(BAD_FILE);
            bytes += n;
            if (bytes > limit) throw new BadInput(limitReason);
            if (parent != null) {
                expanded += n;
                if (expanded > MAX_BATCH) throw new BadInput("ZIP batch exceeds 256 GB.");
                if (bytes > 4 * MIB + (parent.bytes - start) * 256 ||
                        expanded - expandedAtStart > 16 * MIB + original.bytes * 256) {
                    throw new BadInput(EXPANSION);
                }
            }
            return n;
        }
    }
}
