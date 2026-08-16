package de.pdinklag.mcstats.web;

/**
 * Immutable settings for {@link StaticWebserver}.
 *
 * This is a plain final class rather than a record on purpose: the main source set compiles at
 * -source 1.8 and records are a language feature, so a record would not compile here.
 */
public final class WebserverOptions {
    private final String bindAddress;
    private final int port;
    private final int threads;

    public WebserverOptions(String bindAddress, int port, int threads) {
        if (bindAddress == null || bindAddress.isEmpty()) {
            throw new IllegalArgumentException("bindAddress must not be empty");
        }
        // port 0 is legal and means "let the operating system pick a free port"
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port out of range: " + port);
        }
        if (threads < 1) {
            throw new IllegalArgumentException("threads must be at least 1, but was: " + threads);
        }

        this.bindAddress = bindAddress;
        this.port = port;
        this.threads = threads;
    }

    public String getBindAddress() {
        return bindAddress;
    }

    public int getPort() {
        return port;
    }

    public int getThreads() {
        return threads;
    }
}
