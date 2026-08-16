package de.pdinklag.mcstats.web;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import de.pdinklag.mcstats.LogWriter;

/**
 * Serves static files from a document root. Every request the web frontend makes is a plain GET,
 * so there is deliberately nothing dynamic here.
 */
class StaticFileHandler implements HttpHandler {
    private static final String INDEX_FILE_NAME = "index.html";
    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";
    private static final Map<String, String> CONTENT_TYPES = createContentTypes();
    private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.RFC_1123_DATE_TIME
            .withZone(ZoneId.of("GMT")).withLocale(Locale.US);

    private final Path documentRoot;
    private final LogWriter log;

    /**
     * @param documentRoot the document root, already canonicalized by the caller
     * @param log the log to write handler errors to
     */
    StaticFileHandler(Path documentRoot, LogWriter log) {
        this.documentRoot = documentRoot;
        this.log = log;
    }

    @Override
    public void handle(HttpExchange exchange) {
        try {
            respond(exchange);
        } catch (IOException e) {
            // a disconnect mid-transfer is routine at 200+ requests per page load and must stay
            // silent; but a failure before we answered at all (e.g. Files.size()/getLastModifiedTime()
            // throwing something other than NoSuchFileException) is a real fault and must not vanish --
            // getResponseCode() stays -1 until sendResponseHeaders() is called, which distinguishes
            // the two cases exactly
            if (exchange.getResponseCode() == -1) {
                log.writeError("failed to serve " + exchange.getRequestURI(), e);
            }
        } catch (RuntimeException e) {
            // send the response before logging: a LogWriter is an arbitrary implementation, and if
            // it throws, the client must still get its 500 rather than losing the response to that
            sendErrorQuietly(exchange);
            log.writeError("failed to serve " + exchange.getRequestURI(), e);
        } finally {
            exchange.close();
        }
    }

    private static void sendErrorQuietly(HttpExchange exchange) {
        try {
            exchange.sendResponseHeaders(500, -1);
        } catch (IOException e) {
            // headers were already sent, or the client is gone; nothing useful left to do
        }
    }

    private static Map<String, String> createContentTypes() {
        final Map<String, String> types = new HashMap<>();
        types.put("html", "text/html; charset=utf-8");
        types.put("js", "text/javascript; charset=utf-8");
        types.put("css", "text/css; charset=utf-8");
        types.put("json", "application/json; charset=utf-8");
        types.put("png", "image/png");
        types.put("gif", "image/gif");
        types.put("woff2", "font/woff2");
        types.put("txt", "text/plain; charset=utf-8");
        // NOTE: .gz is deliberately a plain binary type and must NEVER be paired with
        // Content-Encoding: gzip -- the frontend fetches these as an arraybuffer and inflates
        // them with pako, so letting the browser inflate them first breaks the whole page.
        types.put("gz", DEFAULT_CONTENT_TYPE);
        return Collections.unmodifiableMap(types);
    }

    private static String contentTypeOf(Path path) {
        final String name = path.getFileName().toString();
        final int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return DEFAULT_CONTENT_TYPE;
        }
        final String extension = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        final String type = CONTENT_TYPES.get(extension);
        return type != null ? type : DEFAULT_CONTENT_TYPE;
    }

    private void respond(HttpExchange exchange) throws IOException {
        final String method = exchange.getRequestMethod();
        final boolean head = "HEAD".equals(method);
        if (!head && !"GET".equals(method)) {
            exchange.getResponseHeaders().set("Allow", "GET, HEAD");
            exchange.sendResponseHeaders(405, -1);
            return;
        }

        final Path target = resolve(exchange.getRequestURI().getPath());
        if (target == null) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        if (!Files.isRegularFile(target)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        final long size;
        final long modifiedMillis;
        try {
            size = Files.size(target);
            modifiedMillis = Files.getLastModifiedTime(target).toMillis();
        } catch (NoSuchFileException e) {
            // the file vanished between the isRegularFile() check above and here -- e.g. the
            // updater rewrote the document root while this request was in flight; treat it the
            // same as if it had never existed rather than dropping the connection
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        final String etag = "\"" + Long.toHexString(size) + "-" + Long.toHexString(modifiedMillis) + "\"";
        exchange.getResponseHeaders().set("ETag", etag);
        exchange.getResponseHeaders().set("Last-Modified", HTTP_DATE.format(Instant.ofEpochMilli(modifiedMillis)));

        if (isNotModified(exchange, etag, modifiedMillis)) {
            exchange.sendResponseHeaders(304, -1);
            return;
        }

        // a 304 must carry its validators but not a body-describing header, so Content-Type is
        // set only once we know we are actually sending one
        exchange.getResponseHeaders().set("Content-Type", contentTypeOf(target));

        if (head) {
            // setting the header explicitly and passing -1 sends the length without a body;
            // this was verified against the JDK server rather than assumed. This relies on the
            // isHeadRequest() || rCode == 304 branch in ExchangeImpl#sendResponseHeaders, which was
            // only added in JDK 18 -- on JDK 17 and earlier this manual header is overwritten with 0
            exchange.getResponseHeaders().set("Content-Length", Long.toString(size));
            exchange.sendResponseHeaders(200, -1);
            return;
        }

        exchange.sendResponseHeaders(200, size);
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(target, out);
        }
    }

    /**
     * Resolves a request path against the document root.
     * @param requestPath the path from the request URI
     * @return the file to serve, or null if the request escapes the document root
     */
    private Path resolve(String requestPath) throws IOException {
        Path target = documentRoot.resolve(stripLeadingSlash(requestPath)).normalize();
        if (Files.isDirectory(target)) {
            target = target.resolve(INDEX_FILE_NAME);
        }
        if (!Files.exists(target)) {
            // nothing to canonicalize; the caller turns this into a 404
            return target.startsWith(documentRoot) ? target : null;
        }

        // normalize() is purely lexical and does not follow symlinks, so canonicalize before
        // deciding whether the target really is inside the document root
        final Path canonical;
        try {
            canonical = target.toRealPath();
        } catch (IOException e) {
            // the file vanished between the Files.exists() check above and this call -- e.g. the
            // updater rewrote the document root while this request was in flight; a merely broken
            // symlink never reaches this catch, since Files.exists() already returns false for one
            return target.startsWith(documentRoot) ? target : null;
        }
        return canonical.startsWith(documentRoot) ? canonical : null;
    }

    private static String stripLeadingSlash(String path) {
        return path.replaceFirst("^/+", "");
    }

    /**
     * Decides whether the client's cached copy is still current.
     * If-None-Match takes precedence over If-Modified-Since, as required by HTTP.
     */
    private static boolean isNotModified(HttpExchange exchange, String etag, long modifiedMillis) {
        final String ifNoneMatch = exchange.getRequestHeaders().getFirst("If-None-Match");
        if (ifNoneMatch != null) {
            for (String candidate : ifNoneMatch.split(",")) {
                final String trimmed = candidate.trim();
                if (trimmed.equals("*") || trimmed.equals(etag)) {
                    return true;
                }
            }
            return false;
        }

        final String ifModifiedSince = exchange.getRequestHeaders().getFirst("If-Modified-Since");
        if (ifModifiedSince != null) {
            try {
                final long since = Instant.from(HTTP_DATE.parse(ifModifiedSince)).toEpochMilli();
                // HTTP dates have one-second resolution, so compare at that granularity
                return modifiedMillis / 1000L <= since / 1000L;
            } catch (DateTimeParseException e) {
                // a malformed date simply means "send the whole thing"
                return false;
            }
        }

        return false;
    }
}
