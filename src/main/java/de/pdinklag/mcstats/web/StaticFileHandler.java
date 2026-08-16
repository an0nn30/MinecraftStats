package de.pdinklag.mcstats.web;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import de.pdinklag.mcstats.LogWriter;

/**
 * Serves static files from a document root. Every request the web frontend makes is a plain GET,
 * so there is deliberately nothing dynamic here.
 */
class StaticFileHandler implements HttpHandler {
    private static final String INDEX_FILE_NAME = "index.html";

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
    public void handle(HttpExchange exchange) throws IOException {
        try {
            respond(exchange);
        } finally {
            exchange.close();
        }
    }

    private void respond(HttpExchange exchange) throws IOException {
        final Path target = resolve(exchange.getRequestURI().getPath());
        if (target == null) {
            exchange.sendResponseHeaders(403, -1);
            return;
        }
        if (!Files.isRegularFile(target)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        final long size = Files.size(target);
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
        final Path canonical = target.toRealPath();
        return canonical.startsWith(documentRoot) ? canonical : null;
    }

    private static String stripLeadingSlash(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
