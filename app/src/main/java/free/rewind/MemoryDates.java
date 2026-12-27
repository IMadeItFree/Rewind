package free.rewind;

import android.util.JsonReader;
import android.util.JsonToken;

import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline, exact joins. Never infer correspondence from ZIP order, mtime or the nearest day. */
final class MemoryDates {
    private static final Pattern DAY = Pattern.compile(
            "^([12][0-9]{3})-([0-9]{2})-([0-9]{2})(?=$|[_ T.-])");
    private static final Pattern CAMERA = Pattern.compile(
            "^(?:(?:IMG|VID|PXL)[_-])?([12][0-9]{3})([0-9]{2})([0-9]{2})[_-][0-9]{6}(?:[._-].*)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern UUID = Pattern.compile(
            "[a-f0-9]{8}-?[a-f0-9]{4}-?[a-f0-9]{4}-?[a-f0-9]{4}-?[a-f0-9]{12}");
    private static final Pattern LAYER = Pattern.compile("[-_](?:main|overlay)$");
    private static final Pattern DOWNLOAD_COPY = Pattern.compile(" \\([0-9]{1,4}\\)$");
    private static final Pattern EXT = Pattern.compile("(?i)\\.(?:jpe?g|png|heic|heif|webp|mov|mp4|zip)$");
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_.+=~-]{1,200}");
    private static final Pattern LINK_ID = Pattern.compile(
            "(?:[?&]|&amp;)(?:mid|media[_-]?id)=([^&#]*)", Pattern.CASE_INSENSITIVE);

    private MemoryDates() {}

    static String key(String name) {
        if (name == null || name.length() > 4096) return "";
        String stem = name.substring(1 + Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')))
                .trim().toLowerCase(Locale.ROOT);
        stem = EXT.matcher(stem).replaceFirst("");
        String unique = DOWNLOAD_COPY.matcher(stem).replaceFirst("");
        String bare = LAYER.matcher(unique).replaceFirst("");
        boolean layer = !bare.equals(unique);
        if (DAY.matcher(bare).find() && bare.length() > 11 && bare.charAt(10) == '_') {
            String tail = bare.substring(11);
            if (layer || UUID.matcher(tail).matches()) bare = tail;
        }
        if (UUID.matcher(bare).matches()) return bare.replace("-", "");
        return layer ? bare : stem;
    }

    // A date-only filename represents a calendar day, never a claimed capture time.
    static long fromName(String name) {
        Matcher m = DAY.matcher(name);
        if (!m.find()) {
            m = CAMERA.matcher(name);
            if (!m.matches()) return 0;
        }
        try {
            LocalDate d = LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)));
            return Math.max(0, d.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli());
        } catch (DateTimeException e) {
            return 0;
        }
    }

    static long utc(String value) {
        if (value == null || value.length() < 10 || value.length() > 48) return 0;
        String date = value.trim();
        try {
            if (date.length() == 10) return fromName(date);
            if (date.endsWith(" UTC")) date = date.substring(0, date.length() - 4) + "Z";
            if (date.charAt(10) == ' ') date = date.substring(0, 10) + "T" + date.substring(11);
            if (date.endsWith("Z") || date.lastIndexOf('+') > 10 || date.lastIndexOf('-') > 10) {
                return Math.max(0, OffsetDateTime.parse(date).toInstant().toEpochMilli());
            }
            return Math.max(0, LocalDateTime.parse(date).toInstant(ZoneOffset.UTC).toEpochMilli());
        } catch (DateTimeException | IndexOutOfBoundsException | ArithmeticException e) {
            return 0;
        }
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
        } catch (IllegalArgumentException | IOException e) {
            return "";
        }
    }

    private static String mediaId(String value) {
        if (!ID.matcher(value).matches() || value.equals(".") || value.equals("..")
                || value.equalsIgnoreCase("null")) return "";
        return key(value);
    }

    // A URL is data, never a request. Do not retain users' tokens, account IDs or GPS details.
    private static String linkKey(String value) {
        Matcher m = LINK_ID.matcher(value);
        if (m.find()) {
            String id = mediaId(decode(m.group(1)));
            if (!id.isEmpty()) return id;
        }
        int end = value.indexOf('?');
        if (end < 0) end = value.length();
        int fragment = value.indexOf('#');
        if (fragment >= 0) end = Math.min(end, fragment);
        String base = decode(value.substring(value.lastIndexOf('/', end - 1) + 1, end));
        return EXT.matcher(base).find() ? key(base) : "";
    }

    static final class SaveFailed extends Exception {
        private static final long serialVersionUID = 1L;
        final Exception failure;
        SaveFailed(Exception cause) { super(cause); this.failure = cause; }
    }

    static final class Summary {
        int rows;
        int matchedKeys;
    }

    /** Parse a row at a time. The sink indexes dates before or after the media arrives. */
    static Summary read(InputStream input, Importer.Sink sink) throws Exception {
        Summary summary = new Summary();
        Reader utf8 = new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder());
        JsonReader json = new JsonReader(new JsonGuard(utf8));
        if (json.peek() == JsonToken.BEGIN_ARRAY) {
            rows(json, sink, summary);
        } else if (json.peek() == JsonToken.BEGIN_OBJECT) {
            json.beginObject();
            while (json.hasNext()) {
                String label = normalize(json.nextName());
                if ((label.equals("savedmedia") || label.equals("memories"))
                        && json.peek() == JsonToken.BEGIN_ARRAY) {
                    rows(json, sink, summary);
                } else {
                    json.skipValue();
                }
            }
            json.endObject();
        } else {
            throw new IOException("Invalid history");
        }
        if (json.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing data");
        return summary;
    }

    private static String normalize(String name) {
        return name.length() > 64 ? "" : name.toLowerCase(Locale.ROOT)
                .replace(" ", "").replace("_", "").replace("-", "");
    }

    private static void rows(JsonReader json, Importer.Sink sink, Summary result) throws Exception {
        json.beginArray();
        while (json.hasNext()) {
            Importer.check(sink);
            if (++result.rows > 250000) throw new IOException("Too many history entries");
            if (json.peek() != JsonToken.BEGIN_OBJECT) {
                json.skipValue();
                continue;
            }
            String id = "", file = "", link = "";
            long when = 0;
            json.beginObject();
            while (json.hasNext()) {
                String label = normalize(json.nextName());
                if (json.peek() != JsonToken.STRING && json.peek() != JsonToken.NUMBER) {
                    json.skipValue();
                    continue;
                }
                switch (label) {
                    case "date":
                    case "timestamp":
                        when = utc(json.nextString());
                        break;
                    case "mediaid":
                    case "mid":
                        id = mediaId(json.nextString());
                        break;
                    case "filename":
                    case "mediafilename":
                    case "mediafile":
                    case "filepath":
                    case "file":
                        file = key(json.nextString());
                        break;
                    case "downloadlink":
                    case "mediadownloadurl":
                    case "downloadurl":
                        String value = json.nextString();
                        if (link.isEmpty() || LINK_ID.matcher(value).find()) {
                            String k = linkKey(value);
                            if (!k.isEmpty()) link = k;
                        }
                        break;
                    default:
                        json.skipValue();
                }
            }
            json.endObject();
            String k = !file.isEmpty() ? file : !id.isEmpty() ? id : link;
            if (when > 0 && !k.isEmpty() && k.length() <= 220) {
                try {
                    sink.date(k, when);
                } catch (Exception e) {
                    // A failed database operation must never be reported as malformed JSON.
                    throw new SaveFailed(e);
                }
                result.matchedKeys++;
            }
        }
        json.endArray();
    }

    /** Bound individual tokens and nesting before JsonReader grows its internal buffers. */
    private static final class JsonGuard extends FilterReader {
        private int depth, length;
        private boolean quoted, escaped;

        JsonGuard(Reader source) { super(source); }

        @Override public int read(char[] chars, int start, int count) throws IOException {
            int n = super.read(chars, start, count);
            for (int i = start; i < start + n; i++) {
                char ch = chars[i];
                if (++length > 65536) throw new IOException("History field too long");
                if (quoted) {
                    if (escaped) escaped = false;
                    else if (ch == '\\') escaped = true;
                    else if (ch == '"') { quoted = false; length = 0; }
                } else {
                    switch (ch) {
                        case '"': quoted = true; break;
                        case '{': case '[':
                            if (++depth > 48) throw new IOException("History nested too deeply");
                            length = 0;
                            break;
                        case '}': case ']': depth--; length = 0; break;
                        case ' ': case '\r': case '\n': case '\t': case ':': case ',':
                            length = 0;
                            break;
                        default: break;
                    }
                }
            }
            return n;
        }
    }
}
