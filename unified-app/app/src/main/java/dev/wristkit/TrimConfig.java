package dev.wristkit;

import android.app.Application;
import android.os.FileObserver;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

final class TrimConfig {
    static final String CONFIG_NAME = "config.json";
    private static final String DIR_NAME = "huawei_trim";

    private final Application app;
    private final File configFile;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile JSONObject layout;
    private volatile JSONObject sportItems;
    private volatile long lastModified = -1L;
    private volatile long lastLength = -1L;
    private FileObserver observer;

    TrimConfig(Application app) {
        this.app = app;
        this.configFile = new File(app.getNoBackupFilesDir(), DIR_NAME + "/" + CONFIG_NAME);
    }

    @SuppressWarnings("deprecation")
    void start() {
        reloadIfNeeded(true);
        File directory = configFile.getParentFile();
        if (directory != null && directory.isDirectory()) {
            observer = new FileObserver(directory.getAbsolutePath(),
                    FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.DELETE) {
                @Override
                public void onEvent(int event, String path) {
                    if (CONFIG_NAME.equals(path) && reloadIfNeeded(false)) {
                        for (Runnable listener : listeners) {
                            try {
                                listener.run();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            };
            observer.startWatching();
        }
    }

    void addListener(Runnable listener) {
        listeners.add(listener);
    }

    Application app() {
        return app;
    }

    private synchronized boolean reloadIfNeeded(boolean force) {
        if (!configFile.isFile()) {
            boolean hadData = layout != null || sportItems != null;
            layout = null;
            sportItems = null;
            lastModified = -1L;
            lastLength = -1L;
            if (hadData || force) LinkageDiagnostics.mark("TRIM_CONFIG_DEFAULTS");
            return hadData || force;
        }
        long mod = configFile.lastModified();
        long len = configFile.length();
        if (!force && mod == lastModified && len == lastLength) {
            return false;
        }
        if (len > 131072) {
            LinkageDiagnostics.mark("TRIM_CONFIG_TOO_LARGE");
            return false;
        }
        try {
            JSONObject doc = new JSONObject(new String(
                    Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8));
            lastModified = mod;
            lastLength = len;
            if (doc.optInt("schema_version", 4) != 4) {
                LinkageDiagnostics.mark("TRIM_CONFIG_UNSUPPORTED_SCHEMA");
                layout = null;
                sportItems = null;
                return true;
            }
            layout = doc.optJSONObject("layout");
            JSONObject sport = doc.optJSONObject("sport");
            sportItems = sport != null ? sport.optJSONObject("items") : null;
            LinkageDiagnostics.mark(isEnabled() ? "TRIM_CONFIG_ENABLED" : "TRIM_CONFIG_PAUSED");
            return true;
        } catch (IOException | JSONException e) {
            LinkageDiagnostics.failure("TRIM_CONFIG_READ_FAILED", e);
            Log.w(DetailTrimModule.TAG, "Failed to reload trim config", e);
            return false;
        }
    }

    boolean isEnabled() {
        JSONObject l = layout;
        return l == null || l.optBoolean("enabled", true);
    }

    int countActiveTrimRules() {
        if (!isEnabled()) return 0;
        int count = 0;
        JSONObject l = layout;
        if (l != null) {
            java.util.Iterator<String> keys = l.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if ("enabled".equals(k) || "watchlink.enabled".equals(k)) continue;
                if (l.optBoolean(k, false)) count++;
            }
        }
        JSONObject s = sportItems;
        if (s != null) {
            java.util.Iterator<String> keys = s.keys();
            while (keys.hasNext()) {
                if (s.optBoolean(keys.next(), false)) count++;
            }
        }
        return count;
    }

    String signature() {
        return lastModified + ":" + lastLength + ":" + isEnabled() + ":" + countActiveTrimRules();
    }

    boolean layout(String key) {
        return layout(key, false);
    }

    boolean layout(String key, boolean defaultValue) {
        if (!isEnabled()) return false;
        JSONObject l = layout;
        return l != null ? l.optBoolean(key, defaultValue) : defaultValue;
    }

    boolean isSportTabHidden(int pageId) {
        if (!isEnabled()) return false;
        JSONObject items = sportItems;
        return items != null && items.optBoolean("tab/" + pageId, false);
    }

    boolean sportItem(String itemKey) {
        return sportItem(itemKey, null, false);
    }

    boolean sportItem(String itemKey, String legacyLayoutKey, boolean defaultValue) {
        if (!isEnabled()) return false;
        JSONObject items = sportItems;
        if (items != null && items.has(itemKey)) {
            return items.optBoolean(itemKey, defaultValue);
        }
        if (legacyLayoutKey != null) {
            JSONObject l = layout;
            if (l != null && l.has(legacyLayoutKey)) {
                return l.optBoolean(legacyLayoutKey, defaultValue);
            }
        }
        return defaultValue;
    }
}
