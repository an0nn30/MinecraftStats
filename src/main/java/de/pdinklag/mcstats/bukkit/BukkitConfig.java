package de.pdinklag.mcstats.bukkit;

import java.nio.file.Path;

import org.bukkit.configuration.Configuration;
import org.bukkit.plugin.Plugin;

import de.pdinklag.mcstats.Config;
import de.pdinklag.mcstats.FileSystemDataSource;
import de.pdinklag.mcstats.web.WebserverOptions;

public class BukkitConfig extends Config {
    private static final String DEFAULT_BIND_ADDRESS = "0.0.0.0";
    private static final int DEFAULT_PORT = 8474;
    private static final int DEFAULT_THREADS = 4;

    private boolean unpackWebFiles = true;
    private int updateInterval = 5;
    private String webSubdir = "stats";
    private boolean webserverEnabled = true;
    private WebserverOptions webserverOptions = new WebserverOptions(DEFAULT_BIND_ADDRESS, DEFAULT_PORT,
            DEFAULT_THREADS);

    public BukkitConfig(Plugin plugin)  {
        // read config
        final Configuration bukkitConfig = plugin.getConfig();

        // create the data source, either for an explicitly configured world or for the default world
        final Path serverPath = Path.of(plugin.getServer().getWorldContainer().getAbsolutePath());
        final String configuredWorldPath = bukkitConfig.getString("data.worldPath");
        if (configuredWorldPath != null && !configuredWorldPath.isEmpty()) {
            getDataSources().add(new FileSystemDataSource(serverPath, Path.of(configuredWorldPath)));
        } else {
            final String defaultWorldName = plugin.getServer().getWorlds().get(0).getName();
            getDataSources().add(new FileSystemDataSource(serverPath, defaultWorldName));
        }

        String documentRoot = bukkitConfig.getString("data.documentRoot");
        if(documentRoot != null) 
        {
            setDocumentRoot(Path.of(documentRoot));
        }

        unpackWebFiles = bukkitConfig.getBoolean("data.unpackWebFiles", unpackWebFiles);
        updateInterval = bukkitConfig.getInt("data.updateInterval", updateInterval);
        webSubdir = bukkitConfig.getString("data.webSubdir", webSubdir);

        webserverEnabled = bukkitConfig.getBoolean("webserver.enabled", webserverEnabled);
        try {
            webserverOptions = new WebserverOptions(
                    bukkitConfig.getString("webserver.bindAddress", DEFAULT_BIND_ADDRESS),
                    bukkitConfig.getInt("webserver.port", DEFAULT_PORT),
                    bukkitConfig.getInt("webserver.threads", DEFAULT_THREADS));
        } catch (IllegalArgumentException e) {
            // a bad value must not stop the plugin from loading -- fall back to the defaults
            plugin.getLogger().warning("Invalid webserver settings (" + e.getMessage()
                    + "), falling back to " + DEFAULT_BIND_ADDRESS + ":" + DEFAULT_PORT);
        }

        final Path pluginDataPath = plugin.getDataFolder().toPath();
        setEventsPath(pluginDataPath.resolve(bukkitConfig.getString("data.eventsDir")));
        setStatsPath(pluginDataPath.resolve(bukkitConfig.getString("data.statsDir")));

        setInactiveDays(bukkitConfig.getInt("players.inactiveDays", getInactiveDays()));
        setMinPlaytime(bukkitConfig.getInt("players.minPlaytime", getMinPlaytime()));
        setUpdateInactive(bukkitConfig.getBoolean("players.updateInactive", isUpdateInactive()));
        setProfileUpdateInterval(bukkitConfig.getInt("players.profileUpdateInterval", getProfileUpdateInterval()));

        setExcludeBanned(bukkitConfig.getBoolean("players.excludeBanned", isExcludeBanned()));
        setExcludeOps(bukkitConfig.getBoolean("players.excludeOps", isExcludeOps()));
        
        getExcludeUUIDs().addAll(bukkitConfig.getStringList("players.excludeUUIDs"));

        setBronzeMedalWeight(bukkitConfig.getInt("crown.bronze", getBronzeMedalWeight()));
        setSilverMedalWeight(bukkitConfig.getInt("crown.silver", getSilverMedalWeight()));
        setGoldMedalWeight(bukkitConfig.getInt("crown.gold", getGoldMedalWeight()));

        setDefaultLanguage(bukkitConfig.getString("client.defaultLanguage", getDefaultLanguage()));
        setPlayersPerPage(bukkitConfig.getInt("client.playersPerPage", getPlayersPerPage()));
        setPlayerCacheUUIDPrefix(bukkitConfig.getInt("client.playerCacheUUIDPrefix", getPlayerCacheUUIDPrefix()));
        setServerName(bukkitConfig.getString("client.serverName", getServerName()));
        setShowLastOnline(bukkitConfig.getBoolean("client.showLastOnline", isShowLastOnline()));
    }

    public String getWebSubdir() {
        return webSubdir;
    }

    public void setWebSubdir(String subdirName) {
        this.webSubdir = subdirName;
    }
    
    public boolean isUnpackWebFiles() {
        return unpackWebFiles;
    }

    public void setUnpackWebFiles(boolean unpackWebFiles) {
        this.unpackWebFiles = unpackWebFiles;
    }

    public int getUpdateInterval() {
        return updateInterval;
    }

    public void setUpdateInterval(int updateInterval) {
        this.updateInterval = updateInterval;
    }

    public boolean isWebserverEnabled() {
        return webserverEnabled;
    }

    public WebserverOptions getWebserverOptions() {
        return webserverOptions;
    }
}
