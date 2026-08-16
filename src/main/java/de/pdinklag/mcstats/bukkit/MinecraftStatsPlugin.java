package de.pdinklag.mcstats.bukkit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.bukkit.plugin.java.JavaPlugin;

import de.pdinklag.mcstats.util.MinecraftServerUtils;
import de.pdinklag.mcstats.web.StaticWebserver;

/**
 * The entry point of the MinecraftStats Bukkit plugin.
 */
public class MinecraftStatsPlugin extends JavaPlugin {
    private static final long TICKS_PER_MINUTE = 60L * MinecraftServerUtils.TICKS_PER_SECOND;
    private static final String BUILTIN_WEB_DIRNAME = "web";

    BukkitConfig config;
    private BukkitUpdater updater;
    // written on the async unpack/update tasks, read from onDisable() on the main thread -- volatile
    // supplies the happens-before edge; without it a stale null here skips close() and leaks the
    // bound socket, the worker threads and the plugin classloader
    private volatile BukkitUpdateTask updateTask;
    private volatile StaticWebserver builtinWebserver;
    private boolean serveOurselves = false;

    @Override
    public void onEnable() {
        // load config
        saveDefaultConfig();
        config = new BukkitConfig(this);

        // detect webserver if necessary
        if (config.getDocumentRoot() == null) {
            final PluginWebserver webserver = PluginWebserver.find(getServer());
            if (webserver != null) {
                getLogger().info(
                        "Exporting to auto-detected webserver document root: " + webserver.getDocumentRoot().toAbsolutePath());

                final Path documentRoot = webserver.getDocumentRoot().resolve(config.getWebSubdir());
                config.setDocumentRoot(documentRoot);
            } else if (config.isWebserverEnabled()) {
                // no other webserver is available, so serve the statistics ourselves
                final Path documentRoot = getDataFolder().toPath().resolve(BUILTIN_WEB_DIRNAME);
                getLogger().info("No webserver plugin found -- using the built-in webserver with document root: "
                        + documentRoot.toAbsolutePath()
                        + " -- set 'webserver.enabled: false' in config.yml to disable this.");

                config.setDocumentRoot(documentRoot);
                serveOurselves = true;
            } else {
                getLogger().warning(
                        "No document root specified -- please state one explictly in the configuration, install a supported plugin featuring a webserver, or enable the built-in webserver!");
                return;
            }
        }

        // unpack what's necessary and then continue
        new UnpackTask(this, config).runTaskAsynchronously(this);
    }

    void onUnpackComplete() {
        // start the webserver only now, so that it never serves a half-unpacked document root
        if (serveOurselves) {
            startWebserver();
        }

        updater = new BukkitUpdater(this, config, new LoggerLogWriter(getLogger()));
        updateTask = new BukkitUpdateTask(updater);
        updateTask.runTaskTimerAsynchronously(this, 0, TICKS_PER_MINUTE * config.getUpdateInterval());
    }

    private void startWebserver() {
        final Path documentRoot = config.getDocumentRoot();
        final StaticWebserver started = new StaticWebserver(documentRoot, config.getWebserverOptions(),
                new LoggerLogWriter(getLogger()));
        try {
            // the document root may not exist yet if web files were not unpacked
            Files.createDirectories(documentRoot);
            started.start();
            builtinWebserver = started;
        } catch (IOException | RuntimeException e) {
            // this runs inside UnpackTask's own try/catch(Exception), which would otherwise log
            // "Failed to unpack resources" and return BEFORE the updater below is ever scheduled --
            // failing to serve must never disable statistics collection, so any unchecked failure
            // here is caught locally instead of being allowed to escape
            getLogger().warning("Failed to start the built-in webserver on "
                    + config.getWebserverOptions().getBindAddress() + ":" + config.getWebserverOptions().getPort()
                    + " (" + e + ") -- statistics are still being collected and written to "
                    + documentRoot.toAbsolutePath());
        }
    }

    @Override
    public void onDisable() {
        if (updateTask != null) {
            updateTask.cancel();
        }
        if (builtinWebserver != null) {
            builtinWebserver.close();
            builtinWebserver = null;
        }
    }
}
