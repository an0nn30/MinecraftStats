package de.pdinklag.mcstats.web;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import de.pdinklag.mcstats.LogWriter;

/**
 * A minimal HTTP server for the MinecraftStats web frontend, so that the plugin does not depend on
 * another plugin's webserver.
 *
 * This uses com.sun.net.httpserver, which despite its package name is a supported, exported JDK API
 * (module jdk.httpserver) and needs no dependency and no --add-exports.
 */
public class StaticWebserver implements AutoCloseable {
    private final Path documentRoot;
    private final WebserverOptions options;
    private final LogWriter log;

    private HttpServer server;
    private ExecutorService executor;

    private static final class NamedThreadFactory implements ThreadFactory {
        private final AtomicInteger counter = new AtomicInteger(0);

        @Override
        public Thread newThread(Runnable runnable) {
            final Thread thread = new Thread(runnable);
            thread.setName("MinecraftStats-webserver-" + counter.incrementAndGet());
            thread.setDaemon(false);
            return thread;
        }
    }

    public StaticWebserver(Path documentRoot, WebserverOptions options, LogWriter log) {
        this.documentRoot = documentRoot;
        this.options = options;
        this.log = log;
    }

    /**
     * Binds the configured address and starts serving.
     * @throws IOException if the address cannot be bound, or the document root cannot be resolved
     */
    public void start() throws IOException {
        // canonicalize once, so the handler can cheaply check that resolved files stay inside
        final Path canonicalRoot = documentRoot.toRealPath();

        final HttpServer httpServer = HttpServer
                .create(new InetSocketAddress(options.getBindAddress(), options.getPort()), 0);
        try {
            httpServer.createContext("/", new StaticFileHandler(canonicalRoot, log));

            final ExecutorService pool = Executors.newFixedThreadPool(options.getThreads(), new NamedThreadFactory());
            httpServer.setExecutor(pool);
            httpServer.start();

            this.server = httpServer;
            this.executor = pool;
        } catch (RuntimeException e) {
            // this.server was never assigned, so close() cannot stop it -- without this, a failure
            // in createContext/newFixedThreadPool/start leaks the already-bound socket
            httpServer.stop(0);
            throw e;
        }

        // 0.0.0.0 is a valid bind address but not a reachable one; show a form a browser can use
        final String displayHost = "0.0.0.0".equals(options.getBindAddress()) ? "localhost" : options.getBindAddress();
        log.writeLine("Webserver listening on http://" + displayHost + ":" + getPort()
                + "/ serving " + canonicalRoot);
    }

    /**
     * @return the port actually bound, which differs from the configured one when that was 0
     */
    public int getPort() {
        return server != null ? server.getAddress().getPort() : options.getPort();
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        // HttpServer#stop does not touch the executor -- without this, the worker threads and a
        // reference to the plugin classloader survive every /reload
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }
}
