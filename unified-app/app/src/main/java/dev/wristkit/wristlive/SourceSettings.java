package dev.wristkit.wristlive;

import android.app.NotificationManager;
import android.content.ContentProvider;
import android.content.ContentProviderClient;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

import dev.wristkit.PlatformProfile;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Cross-process settings & IPC provider shared between the assistant UI,
 * com.miui.notification (Super Island catalog), and com.huawei.health
 * (Watch Live Window relay & Bidirectional/Unidirectional DND sync).
 */
public final class SourceSettings extends ContentProvider {
    public static final Uri URI = Uri.parse("content://dev.wristkit.sources");

    /**
     * 配置推送广播。
     *
     * <p>宿主 {@code com.huawei.health} 的 targetSdk 是 35，受 Android 11+
     * 包可见性限制，在 PackageManager 层可能解析不到本应用的 Provider
     * （表现为 {@code Failed to find provider info}）。Provider 这条路作为
     * 兜底，最可靠的配置下发是这条广播：界面侧每次改动主动推给宿主进程，
     * 宿主在 {@code :DaemonService} 里动态注册接收器接住。
     */
    public static final String ACTION_PUSH_CONFIG = "dev.wristkit.PUSH_CONFIG";
    public static final String EXTRA_CONFIG = "config";

    public static final String LINKAGE_ENABLED_KEY = "linkage.enabled";
    static final Uri LINKAGE_URI = URI.buildUpon().appendPath("linkage").build();
    static final Uri DND_REQUEST_URI = URI.buildUpon().appendPath("dnd-request").build();

    public static final int FOCUS = 1;
    public static final int MEDIA = 2;
    public static final int CALL = 4;
    /** 来源分组：运行中自动发现（小米焦点通知）。 */
    public static final int OBSERVED = 8;

    public static final int DND_OFF = 0;
    public static final int DND_BIDIRECTIONAL = 1;
    public static final int DND_PHONE_TO_WATCH = 2;
    public static final int DND_WATCH_TO_PHONE = 3;

    private static final String KEY_LIVE_ENABLED = "live.enabled";
    private static final String KEY_LIVE_SYNC_ALL_FOCUS = "live.sync_all_focus";
    private static final String KEY_LIVE_SYNC_MEDIA = "live.sync_media";
    private static final String KEY_LIVE_SYNC_CALL = "live.sync_call";
    /**
     * 宽松来源模式：把「用户已勾选来源」的常驻通知也当作实况候选。
     * 没有原生提升标记的旧版实况通知只能靠这条路径识别。
     */

    /**
     * 实况窗模板类型。华为官方文档中 3 表示「进度可视化」模板，
     * 1 表示基础文本模板。项目的进度参数一直写死为 1，
     * 手表端是否按 1 渲染进度条需真机比对，故做成可切换。
     */
    private static final String KEY_LIVE_PROGRESS_TEMPLATE = "live.progress_template";

    /** 勿扰穿透名单：这些包名的通知在手机勿扰期间仍然推送到手表。 */
    private static final String KEY_DND_PASS_APPS = "dnd.pass_apps";

    private static final String KEY_DND_MODE = "dnd.mode";
    private static final String KEY_DND_LAST_DIR = "dnd.last_sync_dir";
    private static final String KEY_DND_LAST_TIME = "dnd.last_sync_time";
    private static final String KEY_DND_LAST_STATE = "dnd.last_sync_state";
    private static final String KEY_DND_WATCH_STATE = "dnd.last_watch_state";

    private static final String KEY_DND_CONFIRMED = "dnd.confirmed";
    private static final String KEY_DND_STATUS = "dnd.status";
    private static final String KEY_DND_REQUEST = "dnd.request";

    /** Provider 不可达日志的限流时间戳（elapsedRealtime）。 */
    private static volatile long unreachableLoggedAt;
    /**
     * 宿主进程内的配置缓存：界面广播（{@link #ACTION_PUSH_CONFIG}）推来的完整快照。
     *
     * <p>宿主（targetSdk 35）受 Android 11+ 包可见性限制可能解析不到本应用的
     * Provider（{@code Failed to find provider}）。此时 {@link #callHost} 用这份
     * 缓存应答只读查询，保证勿扰 / 电量 / 入睡联动不会因通道不可用而整体失效。
     */
    private static volatile Bundle pushedConfig;
    private int expectedWatch = -1;
    private int expectedPhone = -1;
    private long watchEchoUntil;
    private long phoneEchoUntil;
    private Map<String, Source> cachedCatalog;

    public static boolean isSupportedPhone() {
        return PlatformProfile.isSupported();
    }

    /** 当前设备的厂商家族名，用于 UI 文案。 */
    public static String phoneFamilyLabel() {
        return PlatformProfile.familyLabel();
    }

    public static boolean isLinkageEnabled(Context context) {
        return isSupportedPhone() && prefs(context).getBoolean(LINKAGE_ENABLED_KEY, false);
    }

    public static void setLinkageEnabled(Context context, boolean enabled) {
        if (enabled && !isSupportedPhone()) return;
        prefs(context).edit().putBoolean(LINKAGE_ENABLED_KEY, enabled).apply();
        publish(context);
    }

    /**
     * 通知宿主「配置变了」：本地观察者 + 广播推送。
     *
     * <p>广播是包可见性受限时唯一真正到达宿主进程的路径，见
     * {@link #ACTION_PUSH_CONFIG} 的说明。
     */
    private static void publish(Context context) {
        try {
            context.getContentResolver().notifyChange(LINKAGE_URI, null);
        } catch (RuntimeException ignored) {
            // Provider 不可用时通知失败不影响广播。
        }
        pushConfig(context);
    }

    /**
     * 把完整配置打包后广播给 {@code com.huawei.health:DaemonService}。
     *
     * <p>宿主收到后写入进程内缓存，{@code XiaomiLiveRelay} 优先使用它，
     * 不再依赖跨进程 Provider 是否可见。
     */
    /** 记录界面广播推来的配置快照（宿主各进程由 ACTION_PUSH_CONFIG 接收器调用）。 */
    public static void notePushedConfig(Context context, Bundle config) {
        if (config == null || config.isEmpty()) return;
        pushedConfig = new Bundle(config);
        if (context != null) cachedHostContext = context.getApplicationContext();
        // 落盘到宿主自己的 prefs（各进程共享同一文件）：冷启动后、还没收到下一次
        // 推送之前，answerFallback 就有数据可读，避免联动空窗。
        try {
            android.content.SharedPreferences cache = hostCache();
            if (cache == null) return;
            android.content.SharedPreferences.Editor editor = cache.edit().clear();
            for (String key : config.keySet()) {
                Object value = config.get(key);
                if (value instanceof Boolean b) editor.putBoolean(key, b);
                else if (value instanceof Integer i) editor.putInt(key, i);
                else if (value instanceof Long l) editor.putLong(key, l);
                else if (value instanceof String s) editor.putString(key, s);
                else if (value instanceof String[] a) editor.putString(key, String.join("\u0000", a));
            }
            editor.apply();
        } catch (RuntimeException ignored) {
        }
    }

    private static android.content.SharedPreferences hostCache() {
        // 任何宿主进程都能读写：包内 SharedPreferences 文件跨进程共享同一份。
        Context app = cachedHostContext;
        return app == null ? null : app.getSharedPreferences("wristkit_host_cache", Context.MODE_PRIVATE);
    }

    /** Provider 不可达时的宿主上下文缓存（callHost 顺手记录，供兜底持久化用）。 */
    private static volatile Context cachedHostContext;

    public static void pushConfig(Context context) {
        if (context == null) return;
        try {
            Bundle config = new Bundle();
            config.putBoolean("liveEnabled", isLinkageEnabled(context) && isLiveEnabled(context));
            config.putBoolean("syncAllFocus", isSyncAllFocus(context));
            config.putBoolean("syncMedia", isSyncMedia(context));
            config.putBoolean("syncCall", isSyncCall(context));
            config.putBoolean("probe", prefs(context).getBoolean("live.probe", false));
            config.putInt("progressTemplate", getProgressTemplate(context));
            // 联动 / 电量 / 入睡配置随包下发：Provider 不可达时宿主侧按这份快照应答。
            config.putBoolean("linkageEnabled", isLinkageEnabled(context));
            config.putInt("dndMode", getDndMode(context));
            config.putLong("dndRequest", prefs(context).getLong(KEY_DND_REQUEST, 0));
            config.putStringArray("dndPassApps", getDndPassApps(context).toArray(new String[0]));
            config.putBoolean("calendarAlarmEnabled", isCalendarAlarmEnabled(context));
            config.putBoolean("batteryEnabled", isBatteryEnabled(context));
            config.putBoolean("watch_low_enabled", isBatteryWatchLowEnabled(context));
            config.putInt("watch_low_threshold", getBatteryWatchLowThreshold(context));
            config.putBoolean("watch_charged_enabled", isBatteryWatchChargedEnabled(context));
            config.putInt("watch_charged_threshold", getBatteryWatchChargedThreshold(context));
            config.putBoolean("phone_low_enabled", isBatteryPhoneLowEnabled(context));
            config.putInt("phone_low_threshold", getBatteryPhoneLowThreshold(context));
            config.putBoolean("phone_full_enabled", isBatteryPhoneFullEnabled(context));
            config.putBoolean("sleep_dnd_on_sleep", isSleepDndOnSleep(context));
            config.putBoolean("sleep_dnd_off_on_wake", isSleepDndOffOnWake(context));
            config.putBoolean("sleep_pause_media", isSleepPauseMedia(context));
            // 净化（purge.*）随包下发，宿主侧 answerFallback 用快照应答。
            config.putBoolean("purge.release_main", getPurgeSwitch(context, "purge.release_main"));
            config.putBoolean("purge.release_on_task_removed", getPurgeSwitch(context, "purge.release_on_task_removed"));
            config.putBoolean("purge.disable_monitors", getPurgeSwitch(context, "purge.disable_monitors"));
            config.putBoolean("purge.disable_telemetry", getPurgeSwitch(context, "purge.disable_telemetry"));
            config.putBoolean("purge.trim_startup_sdks", getPurgeSwitch(context, "purge.trim_startup_sdks"));
            config.putBoolean("purge.throttle_periodic", getPurgeSwitch(context, "purge.throttle_periodic"));
            config.putInt("purge.cloud_hours", getPurgeHours(context, "purge.cloud_hours", 6));
            config.putInt("purge.token_hours", getPurgeHours(context, "purge.token_hours", 1));
            config.putBoolean("dnd_silent_push", isDndSilentPush(context));
            config.putBoolean("host_keepalive", isKeepalive(context));
            java.util.ArrayList<String> enabledPackages = new java.util.ArrayList<>();
            java.util.ArrayList<Integer> categories = new java.util.ArrayList<>();
            java.util.ArrayList<String> disabledPackages = new java.util.ArrayList<>();
            for (Map.Entry<String, Source> entry : list(context).entrySet()) {
                if (!enabled(context, entry.getKey())) {
                    // 显式关闭的单独收集：全部应用模式下它是「屏蔽例外」，宿主要按它拦截。
                    if (isExplicitlyDisabled(context, entry.getKey())) {
                        disabledPackages.add(entry.getKey());
                    }
                    continue;
                }
                enabledPackages.add(entry.getKey());
                categories.add(entry.getValue().categories);
            }
            appendMissingEnabled(context, enabledPackages, categories);
            appendMissingDisabled(context, disabledPackages);
            config.putStringArrayList("enabledPackages", enabledPackages);
            config.putIntegerArrayList("categoryValues", categories);
            config.putStringArrayList("disabledPackages", disabledPackages);
            Intent intent = new Intent(ACTION_PUSH_CONFIG);
            intent.putExtra(EXTRA_CONFIG, config);
            context.sendBroadcast(intent);
        } catch (RuntimeException error) {
            android.util.Log.w("SourceSettings", "pushConfig failed", error);
        }
    }

    /**
     * 把「勾选了、但不在系统来源清单里」的包补进启用列表。
     *
     * <p>{@link #list} 依赖小米焦点通知分组，可能漏掉实际在推卡的包。
     * 只按 {@code list()} 生成 {@code enabledPackages}，推给宿主后会把漏掉的源
     * 判成「未启用」，卡片被整体过滤。这里以 SharedPreferences 里的真实勾选状态
     * 为准补齐——那正是 {@link #enabled} 读的地方。
     */
    private static void appendMissingEnabled(Context context,
                                             java.util.List<String> packages,
                                             java.util.List<Integer> categories) {
        try {
            for (Map.Entry<String, ?> entry : prefs(context).getAll().entrySet()) {
                String key = entry.getKey();
                if (!(entry.getValue() instanceof Boolean) || !((Boolean) entry.getValue())) continue;
                if (!looksLikePackage(key) || packages.contains(key)) continue;
                packages.add(key);
                categories.add(0);
            }
        } catch (RuntimeException ignored) {
            // 补齐失败不影响已收集到的启用项。
        }
    }

    /** 粗判一个偏好键是不是包名（排除 live.* / dnd.* 这类设置项）。 */
    private static boolean looksLikePackage(String key) {
        if (key == null || key.startsWith("live.") || key.startsWith("dnd.")) return false;
        int first = key.indexOf('.');
        return first > 0 && key.indexOf('.', first + 1) > 0 && key.length() < 80;
    }

    /** 与 {@link #appendMissingEnabled} 对称：把「显式关闭、但不在系统来源清单里」的包补进屏蔽列表。 */
    private static void appendMissingDisabled(Context context, java.util.List<String> packages) {
        try {
            for (Map.Entry<String, ?> entry : prefs(context).getAll().entrySet()) {
                String key = entry.getKey();
                if (!(entry.getValue() instanceof Boolean) || ((Boolean) entry.getValue())) continue;
                if (!looksLikePackage(key) || packages.contains(key)) continue;
                packages.add(key);
            }
        } catch (RuntimeException ignored) {
            // 补齐失败不影响已收集到的屏蔽项。
        }
    }

    public static boolean hostLinkageEnabled(Context context) {
        try {
            Bundle result = callHost(context, "linkage_config", null, null);
            return result != null && result.getBoolean("enabled");
        } catch (RuntimeException error) {
            return false;
        }
    }

    /**
     * 跨进程读取本 Provider。
     *
     * <p>不能直接用 {@link android.content.ContentResolver#call(Uri, String, String, Bundle)}：
     * 该方法只查询调用方进程内已缓存的 Provider 句柄，句柄不存在时直接抛
     * {@code IllegalArgumentException: Unknown authority}，不会主动拉取。
     * 被 hook 的宿主进程（如 com.huawei.health:DaemonService）首次调用时
     * 可能没有缓存句柄，表现为联动全部静默失效。这里显式获取客户端句柄。
     *
     * @return Provider 返回的 Bundle；无法获取或调用失败时返回 null，由调用方记录诊断。
     */
    public static Bundle callHost(Context context, String method, String arg, Bundle extras) {
        if (context == null || method == null) return null;
        if (cachedHostContext == null) cachedHostContext = context.getApplicationContext();
        ContentProviderClient client = null;
        // debug 提示：这里每 30 秒最多打一条「Provider 不可达」日志。
        try {
            client = context.getContentResolver().acquireContentProviderClient(URI);
            if (client == null) {
                // 宿主拉不起本模块进程时这里每条通知都会失败，日志必须限流，
                // 否则刷满 logcat。
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - unreachableLoggedAt > 30_000L) {
                    unreachableLoggedAt = now;
                    android.util.Log.w("SourceSettings",
                            "acquireContentProviderClient returned null for " + URI
                                    + " (host cannot start this app on current ROM)");
                }
                return answerFallback(context, method, arg);
            }
            return client.call(method, arg, extras);
        } catch (RemoteException | RuntimeException error) {
            android.util.Log.w("SourceSettings", "callHost(" + method + ") failed", error);
            return answerFallback(context, method, arg);
        } finally {
            if (client != null) {
                try {
                    client.close();
                } catch (RuntimeException ignored) {
                    // 关闭失败不影响本次结果。
                }
            }
        }
    }

    // —— Provider 不可达时的宿主侧兜底 ——
    //
    // 宿主（targetSdk 35）在部分 ROM 上解析不到本应用的 Provider。兜底逻辑：
    // 只读配置应答界面广播推来的快照；勿扰握手用进程内状态机（与 Provider 里的
    // 同构，只是活在宿主进程里）。握手状态跨进程无需一致——写表和应用都发生在
    // :PhoneService，它的状态自洽即可。

    private static final int FB_NOT_SET = Integer.MIN_VALUE;
    private static volatile int fbExpectedWatch = FB_NOT_SET;
    private static volatile int fbExpectedPhone = FB_NOT_SET;
    private static volatile long fbWatchEchoUntil;
    private static volatile long fbPhoneEchoUntil;
    private static volatile long fbLastWatchWriteAt;
    private static volatile int fbLastWatchState = 2;
    private static volatile boolean fbPhoneSuppress = true;
    private static volatile String fbDndStatus = "";

    /**
     * 兜底握手的联动记录：内存 + 宿主 no_backup 下的小文件（界面经 Root 读取展示）。
     * Provider 可达时记录走 {@code recordDndSync} 进应用 prefs，两条路互补。
     */
    private static volatile String fbLastDirection = "";
    private static volatile long fbLastSyncAt;
    private static volatile int fbLastSyncState = 2;

    private static void recordFallbackSync(String direction, int state) {
        long now = System.currentTimeMillis();
        fbLastDirection = direction;
        fbLastSyncAt = now;
        fbLastSyncState = state;
        try {
            Context app = cachedHostContext;
            if (app == null) return;
            java.io.File dir = new java.io.File(app.getNoBackupFilesDir(), "huawei_trim");
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            java.io.File file = new java.io.File(dir, "dnd_record.json");
            // 历史数组（新条目在前，保留 20 条）；兼容旧的单对象格式。
            org.json.JSONArray history = new org.json.JSONArray();
            if (file.isFile()) {
                String old = new String(java.nio.file.Files.readAllBytes(file.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                try {
                    if (old.startsWith("[")) {
                        history = new org.json.JSONArray(old);
                    } else if (old.startsWith("{")) {
                        history.put(new org.json.JSONObject(old));
                    }
                } catch (Throwable ignored) {
                }
            }
            org.json.JSONObject entry = new org.json.JSONObject();
            entry.put("direction", direction);
            entry.put("time", now);
            entry.put("state", state);
            org.json.JSONArray merged = new org.json.JSONArray();
            merged.put(entry);
            for (int i = 0; i < history.length() && i < 19; i++) merged.put(history.get(i));
            java.io.Writer writer = new java.io.FileWriter(file, false);
            try {
                writer.write(merged.toString());
            } finally {
                writer.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static Bundle snapshot() {
        Bundle cache = pushedConfig;
        if (cache != null) return cache;
        android.content.SharedPreferences prefs = hostCache();
        if (prefs == null) return null;
        Bundle loaded = new Bundle();
        try {
            for (java.util.Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
                Object value = entry.getValue();
                if (value instanceof Boolean b) loaded.putBoolean(entry.getKey(), b);
                else if (value instanceof Integer i) loaded.putInt(entry.getKey(), i);
                else if (value instanceof Long l) loaded.putLong(entry.getKey(), l);
                else if (value instanceof String s) {
                    if (s.indexOf('\u0000') >= 0) loaded.putStringArray(entry.getKey(), s.split("\u0000"));
                    else loaded.putString(entry.getKey(), s);
                }
            }
        } catch (RuntimeException ignored) {
        }
        if (loaded.isEmpty()) return null;
        pushedConfig = loaded;
        return loaded;
    }

    /**
     * Provider 不可达时的应答：只读配置来自推送快照，勿扰握手走宿主侧状态机。
     * 拿不到快照且方法没有本地语义时返回 null，调用方维持原有降级行为。
     */
    private static Bundle answerFallback(Context context, String method, String arg) {
        Bundle cache = snapshot();
        switch (method) {
            case "linkage_config": {
                Bundle out = new Bundle();
                out.putBoolean("enabled", cache != null && cache.getBoolean("linkageEnabled", false));
                return out;
            }
            case "dnd_config": {
                Bundle out = new Bundle();
                out.putInt("mode", cache == null ? DND_OFF : cache.getInt("dndMode", DND_OFF));
                out.putLong("request", cache == null ? 0L : cache.getLong("dndRequest", 0L));
                out.putStringArray("dndPassApps", cache == null ? null : cache.getStringArray("dndPassApps"));
                return out;
            }
            case "calendar_config": {
                Bundle out = new Bundle();
                out.putBoolean("enabled", cache != null && cache.getBoolean("linkageEnabled", false)
                        && cache.getBoolean("calendarAlarmEnabled", false));
                return out;
            }
            case "battery_config": {
                if (cache == null) return null;
                Bundle out = new Bundle();
                out.putBoolean("battery_enabled", cache.getBoolean("batteryEnabled", true));
                out.putBoolean("watch_low_enabled", cache.getBoolean("watch_low_enabled", true));
                out.putInt("watch_low_threshold", cache.getInt("watch_low_threshold", 20));
                out.putBoolean("watch_charged_enabled", cache.getBoolean("watch_charged_enabled", false));
                out.putInt("watch_charged_threshold", cache.getInt("watch_charged_threshold", 100));
                out.putBoolean("phone_low_enabled", cache.getBoolean("phone_low_enabled", true));
                out.putInt("phone_low_threshold", cache.getInt("phone_low_threshold", 20));
                out.putBoolean("phone_full_enabled", cache.getBoolean("phone_full_enabled", true));
                return out;
            }
            case "sleep_config": {
                if (cache == null) return null;
                Bundle out = new Bundle();
                out.putBoolean("linkage_enabled", cache.getBoolean("linkageEnabled", false));
                out.putBoolean("sleep_dnd_on_sleep", cache.getBoolean("sleep_dnd_on_sleep", false));
                out.putBoolean("sleep_dnd_off_on_wake", cache.getBoolean("sleep_dnd_off_on_wake", false));
                out.putBoolean("sleep_pause_media", cache.getBoolean("sleep_pause_media", false));
                return out;
            }
            case "purge_config": {
                if (cache == null) return null;
                Bundle out = new Bundle();
                for (String key : new String[]{
                        "purge.release_main", "purge.release_on_task_removed",
                        "purge.disable_monitors", "purge.disable_telemetry",
                        "purge.trim_startup_sdks", "purge.throttle_periodic"}) {
                    out.putBoolean(key, cache.getBoolean(key, false));
                }
                out.putInt("purge.cloud_hours", cache.getInt("purge.cloud_hours", 6));
                out.putInt("purge.token_hours", cache.getInt("purge.token_hours", 1));
                out.putBoolean("dnd_silent_push", cache.getBoolean("dnd_silent_push", true));
                out.putBoolean("host_keepalive", cache.getBoolean("host_keepalive", true));
                return out;
            }
            case "dnd_status": {
                Bundle out = new Bundle();
                out.putString("status", fbDndStatus);
                out.putString("direction", fbLastDirection);
                out.putLong("time", fbLastSyncAt);
                out.putInt("state", fbLastSyncState);
                return out;
            }
            case "begin_watch_write": {
                // 与 Provider 语义一致：记下回声窗口并放行。allowed=false 会让
                // 手机→手表的勿扰写表在发送前就退出——这是该方向一直失效的根因。
                // 回声窗收到第一条匹配回报即失效（一次性），窗口 3 秒够蓝牙往返。
                int state = parseIntOr(arg, 2);
                fbExpectedWatch = state;
                fbWatchEchoUntil = android.os.SystemClock.elapsedRealtime() + 3_000L;
                fbLastWatchWriteAt = android.os.SystemClock.elapsedRealtime();
                Bundle out = new Bundle();
                out.putBoolean("allowed", true);
                return out;
            }
            case "end_watch_write": {
                if (fbExpectedWatch == FB_NOT_SET
                        && android.os.SystemClock.elapsedRealtime() - fbLastWatchWriteAt < 3_000L) {
                    fbExpectedWatch = fbLastWatchState;
                }
                return new Bundle();
            }
            case "report_watch_dnd": {
                fbLastWatchState = parseIntOr(arg, 2);
                recordFallbackSync("watch_to_phone", fbLastWatchState);
                return new Bundle();
            }
            case "report_phone_dnd":
                recordFallbackSync("phone_to_watch", parseIntOr(arg, 2));
                return new Bundle();
            case "report_phone_guard":
                return new Bundle();
            case "watch_changed":
                return fallbackWatchChanged(context, cache, arg);
            case "phone_changed":
                return fallbackPhoneChanged(context);
            default:
                return null;
        }
    }

    private static Bundle fallbackWatchChanged(Context context, Bundle cache, String arg) {
        int state = parseIntOr(arg, 2);
        long now = android.os.SystemClock.elapsedRealtime();
        // 回声窗一次性：只吞自己写表触发的第一条回报。旧实现整窗都吞，
        // 失败的推送会把之后 8 秒内真实的表端开关全吞掉（手表→手机不灵敏的根因）。
        if (fbExpectedWatch == state && now <= fbWatchEchoUntil) {
            fbExpectedWatch = FB_NOT_SET;
            return new Bundle();
        }
        if (now > fbWatchEchoUntil) fbExpectedWatch = FB_NOT_SET;
        int mode = cache == null ? DND_OFF : cache.getInt("dndMode", DND_OFF);
        if (!sendsToPhone(mode)) return new Bundle();
        // 不在此处检查勿扰授权：应用动作走通知监听器的 requestInterruptionFilter，
        // 不需要授权（见 DndSyncBridge.requestPhoneDnd）。
        boolean apply = fbLastWatchState != state
                || isPhoneDndActive(context) != (state == 1);
        fbLastWatchState = state;
        Bundle out = new Bundle();
        if (apply) {
            fbExpectedPhone = state;
            fbPhoneEchoUntil = now + 2_000L;
            out.putBoolean("apply", true);
        }
        return out;
    }

    private static Bundle fallbackPhoneChanged(Context context) {
        Bundle out = new Bundle();
        if (!fbPhoneSuppress) {
            int current = isPhoneDndActive(context) ? 1 : 0;
            if (fbExpectedPhone == current
                    && android.os.SystemClock.elapsedRealtime() <= fbPhoneEchoUntil) {
                out.putBoolean("echo", true);
                return out;
            }
        }
        fbPhoneSuppress = false;
        out.putBoolean("echo", false);
        return out;
    }

    private static int parseIntOr(String value, int fallback) {
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public static boolean isCalendarAlarmEnabled(Context context) {
        return prefs(context).getBoolean("calendar.alarm_enabled", false);
    }

    public static boolean isDndSilentPush(Context context) {
        return prefs(context).getBoolean("dnd.silent_push", true);
    }

    public static void setDndSilentPush(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("dnd.silent_push", enabled).apply();
        publish(context);
    }

    public static boolean isKeepalive(Context context) {
        return prefs(context).getBoolean("host.keepalive", true);
    }

    public static void setKeepalive(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("host.keepalive", enabled).apply();
        publish(context);
    }

    // —— 运动健康净化（purge.*）——

    public static boolean getPurgeSwitch(Context context, String key) {
        return prefs(context).getBoolean(key, false);
    }

    public static void setPurgeSwitch(Context context, String key, boolean enabled) {
        prefs(context).edit().putBoolean(key, enabled).apply();
        publish(context);
    }

    public static int getPurgeHours(Context context, String key, int fallback) {
        return prefs(context).getInt(key, fallback);
    }

    public static void setPurgeHours(Context context, String key, int hours) {
        prefs(context).edit().putInt(key, hours).apply();
        publish(context);
    }

    public static void setCalendarAlarmEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("calendar.alarm_enabled", enabled).apply();
    }

    // —— 电量提醒（手机 ↔ 手表）——

    public static boolean isBatteryEnabled(Context context) {
        return prefs(context).getBoolean("battery.enabled", true);
    }

    public static void setBatteryEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("battery.enabled", enabled).apply();
        publish(context);
    }

    public static boolean isBatteryWatchLowEnabled(Context context) {
        return prefs(context).getBoolean("battery.watch_low_enabled", true);
    }

    public static void setBatteryWatchLowEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("battery.watch_low_enabled", enabled).apply();
        publish(context);
    }

    public static int getBatteryWatchLowThreshold(Context context) {
        return prefs(context).getInt("battery.watch_low_threshold", 20);
    }

    public static void setBatteryWatchLowThreshold(Context context, int percent) {
        prefs(context).edit().putInt("battery.watch_low_threshold",
                dev.wristkit.wristlink.BatteryAlertPolicy.clampLowThreshold(percent)).apply();
        publish(context);
    }

    public static boolean isBatteryWatchChargedEnabled(Context context) {
        return prefs(context).getBoolean("battery.watch_charged_enabled", false);
    }

    public static void setBatteryWatchChargedEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("battery.watch_charged_enabled", enabled).apply();
        publish(context);
    }

    public static int getBatteryWatchChargedThreshold(Context context) {
        return prefs(context).getInt("battery.watch_charged_threshold", 100);
    }

    public static void setBatteryWatchChargedThreshold(Context context, int percent) {
        prefs(context).edit().putInt("battery.watch_charged_threshold",
                dev.wristkit.wristlink.BatteryAlertPolicy.clampChargeThreshold(percent)).apply();
        publish(context);
    }

    public static boolean isBatteryPhoneLowEnabled(Context context) {
        return prefs(context).getBoolean("battery.phone_low_enabled", true);
    }

    public static void setBatteryPhoneLowEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("battery.phone_low_enabled", enabled).apply();
        publish(context);
    }

    public static int getBatteryPhoneLowThreshold(Context context) {
        return prefs(context).getInt("battery.phone_low_threshold", 20);
    }

    public static void setBatteryPhoneLowThreshold(Context context, int percent) {
        prefs(context).edit().putInt("battery.phone_low_threshold",
                dev.wristkit.wristlink.BatteryAlertPolicy.clampLowThreshold(percent)).apply();
        publish(context);
    }

    public static boolean isBatteryPhoneFullEnabled(Context context) {
        return prefs(context).getBoolean("battery.phone_full_enabled", true);
    }

    public static void setBatteryPhoneFullEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("battery.phone_full_enabled", enabled).apply();
        publish(context);
    }

    // —— 入睡联动 ——

    public static boolean isSleepDndOnSleep(Context context) {
        return prefs(context).getBoolean("sleep.dnd_on_sleep", false);
    }

    public static void setSleepDndOnSleep(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("sleep.dnd_on_sleep", enabled).apply();
        publish(context);
    }

    public static boolean isSleepDndOffOnWake(Context context) {
        return prefs(context).getBoolean("sleep.dnd_off_on_wake", false);
    }

    public static void setSleepDndOffOnWake(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("sleep.dnd_off_on_wake", enabled).apply();
        publish(context);
    }

    public static boolean isSleepPauseMedia(Context context) {
        return prefs(context).getBoolean("sleep.pause_media", false);
    }

    public static void setSleepPauseMedia(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("sleep.pause_media", enabled).apply();
        publish(context);
    }

    public static boolean sendsToWatch(int mode) {
        return mode == DND_BIDIRECTIONAL || mode == DND_PHONE_TO_WATCH;
    }

    private static boolean sendsToPhone(int mode) {
        return mode == DND_BIDIRECTIONAL || mode == DND_WATCH_TO_PHONE;
    }

    public static void requestPhoneSync(Context context) {
        if (!sendsToWatch(getDndMode(context))) return;
        prefs(context).edit().putLong(KEY_DND_REQUEST, prefs(context).getLong(KEY_DND_REQUEST, 0) + 1)
                .putString(KEY_DND_STATUS, "watch_pending").apply();
        context.getContentResolver().notifyChange(DND_REQUEST_URI, null);
    }

    public static String getDndStatus(Context context) {
        return prefs(context).getString(KEY_DND_STATUS, "");
    }

    /**
     * 实况窗常见来源应用预置名单（外卖 / 出行 / 快递等）。
     * 小米超级岛新出现的来源会按焦点通知自动入册，无需手动维护。
     */
    private static final String[] ORIGINAL_PACKAGES = {
            "com.sankuai.meituan",
            "com.sankuai.meituan.takeoutnew",
            "me.ele",
            "com.taobao.taobao",
            "com.taobao.litetao",
            "com.jingdong.app.mall",
            "com.sdu.didi.psnger",
            "com.autonavi.minimap",
            "com.MobileTicket",
            "ctrip.android.view",
            "com.cainiao.wireless",
            "com.sf.activity"
    };
    private static final String[] ORIGINAL_LABELS = {
            "美团",
            "美团外卖",
            // me.ele 已由饿了么更名「淘宝闪购」（上海拉扎斯，2025），保持包名兼容。
            "淘宝闪购",
            "淘宝",
            "淘宝特价版",
            "京东",
            "滴滴出行",
            "高德地图",
            "铁路12306",
            "携程旅行",
            "菜鸟",
            "顺丰速运"
    };

    /** 媒体播放类来源：卡片无通知载体，单独一组便于勾选。 */
    private static final String[] MEDIA_PACKAGES = {
            "tv.danmaku.bili",
            "com.ss.android.ugc.aweme",
            "com.netease.cloudmusic",
            "com.tencent.qqmusic",
            "com.kugou.android",
            "com.kuwo.player",
            "com.ximalaya.ting.android"
    };
    private static final String[] MEDIA_LABELS = {
            "哔哩哔哩",
            "抖音",
            "网易云音乐",
            "QQ音乐",
            "酷狗音乐",
            "酷我音乐",
            "喜马拉雅"
    };

    /** 预置媒体来源包名，供 {@link #list} 与媒体卡归因共用。 */
    public static String[] mediaPackages() {
        return MEDIA_PACKAGES.clone();
    }

    public static final class Source {
        public final String pkg;
        public final String title;
        public final int categories;

        public Source(String pkg, String title, int categories) {
            this.pkg = pkg;
            this.title = title;
            this.categories = categories;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("sources", Context.MODE_PRIVATE);
    }

    public static Map<String, Source> list(Context context) {
        Map<String, Source> sources = new LinkedHashMap<>();
        if (readGroup(context, FOCUS).length() == 0) {
            for (int i = 0; i < ORIGINAL_PACKAGES.length; i++) {
                merge(sources, ORIGINAL_PACKAGES[i], ORIGINAL_LABELS[i], FOCUS);
            }
        }
        if (readGroup(context, MEDIA).length() == 0) {
            for (int i = 0; i < MEDIA_PACKAGES.length; i++) {
                merge(sources, MEDIA_PACKAGES[i], MEDIA_LABELS[i], MEDIA);
            }
        }
        for (int category : new int[]{FOCUS, MEDIA, CALL, OBSERVED}) {
            JSONObject group = readGroup(context, category);
            group.keys().forEachRemaining(pkg -> merge(sources, pkg, group.optString(pkg, pkg), category));
        }
        return sources;
    }

    public static int catalogCount(Context context) {
        return list(context).size();
    }

    public static boolean hasXiaomiCatalog(Context context) {
        return readGroup(context, FOCUS).length() > 0
                || readGroup(context, MEDIA).length() > 0
                || readGroup(context, CALL).length() > 0;
    }

    private static void merge(Map<String, Source> sources, String pkg, String title, int category) {
        Source old = sources.get(pkg);
        String label = title.equals(pkg) && old != null ? old.title : title;
        sources.put(pkg, new Source(pkg, label, category | (old == null ? 0 : old.categories)));
    }

    private static JSONObject readGroup(Context context, int category) {
        try {
            return new JSONObject(prefs(context).getString("catalog." + category, "{}"));
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    public static void setEnabled(Context context, String name, boolean enabled) {
        prefs(context).edit().putBoolean(name, enabled).apply();
        publish(context);
    }

    public static boolean enabled(Context context, String name) {
        return prefs(context).getBoolean(name, false);
    }

    /**
     * 默认挂载的应用：首次安装/清空配置后预勾选，用户可随时关闭。
     *
     * <p>覆盖最常用的实况场景——时钟计时器、外卖配送（京东/美团/饿了么）、打车导航。
     * 预勾选只是「初始值」，之后一切以用户开关为准（关闭过就不会被重新打开）。
     */
    private static final String[] DEFAULT_ENABLED = {
            "com.android.deskclock",
            "com.jingdong.app.mall", "com.sankuai.meituan", "me.ele",
            "com.sdu.didi.psenger", "com.autonavi.minimap"
    };

    /** 首次运行时给常用应用挂上默认开关；已处理过则跳过（尊重用户后续改动）。 */
    public static void ensureDefaults(Context context) {
        if (context == null) return;
        try {
            android.content.SharedPreferences prefs = prefs(context);
            if (prefs.getBoolean("defaults.applied", false)) return;
            android.content.SharedPreferences.Editor editor = prefs.edit();
            for (String pkg : DEFAULT_ENABLED) {
                if (!prefs.contains(pkg)) editor.putBoolean(pkg, true);
            }
            editor.putBoolean("defaults.applied", true);
            editor.apply();
            publish(context);
        } catch (RuntimeException error) {
            android.util.Log.w("SourceSettings", "ensureDefaults failed", error);
        }
    }

    /** 该来源是否被用户显式关闭（区别于「从未设置」——未设置按模式默认）。 */
    public static boolean isExplicitlyDisabled(Context context, String name) {
        android.content.SharedPreferences prefs = prefs(context);
        return prefs.contains(name) && !prefs.getBoolean(name, true);
    }

    /**
     * 生效态勾选：全部应用模式下「从未设置」默认转发、显式关闭即屏蔽；
     * 仅选中模式下仅显式开启才转发。
     */
    public static boolean effectiveEnabled(Context context, String name) {
        return isSyncAllFocus(context) ? !isExplicitlyDisabled(context, name) : enabled(context, name);
    }

    public static boolean isLiveEnabled(Context context) {
        return prefs(context).getBoolean(KEY_LIVE_ENABLED, true);
    }

    public static void setLiveEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_LIVE_ENABLED, enabled).apply();
        publish(context);
    }

    public static boolean isSyncAllFocus(Context context) {
        return prefs(context).getBoolean(KEY_LIVE_SYNC_ALL_FOCUS, false);
    }

    public static void setSyncAllFocus(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_LIVE_SYNC_ALL_FOCUS, enabled).apply();
        publish(context);
    }

    public static boolean isSyncMedia(Context context) {
        return prefs(context).getBoolean(KEY_LIVE_SYNC_MEDIA, false);
    }

    public static void setSyncMedia(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_LIVE_SYNC_MEDIA, enabled).apply();
        publish(context);
    }

    public static boolean isSyncCall(Context context) {
        return prefs(context).getBoolean(KEY_LIVE_SYNC_CALL, false);
    }

    public static void setSyncCall(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(KEY_LIVE_SYNC_CALL, enabled).apply();
        publish(context);
    }

    /**
     * 实况窗模板类型：1 = 基础文本，3 = 进度可视化（华为官方取值）。
     * 默认 1，与改动前的行为一致；改 3 用于真机比对进度条是否出现。
     */
    public static int getProgressTemplate(Context context) {
        return prefs(context).getInt(KEY_LIVE_PROGRESS_TEMPLATE, 1) == 3 ? 3 : 1;
    }

    public static void setProgressTemplate(Context context, int template) {
        prefs(context).edit().putInt(KEY_LIVE_PROGRESS_TEMPLATE, template == 3 ? 3 : 1).apply();
        publish(context);
    }

    /**
     * 勿扰穿透名单。手机处于勿扰、通知按规则本该被拦下时，
     * 名单内应用的通知仍然推送到手表，避免漏掉家人消息这类关键提醒。
     */
    public static java.util.Set<String> getDndPassApps(Context context) {
        String raw = prefs(context).getString(KEY_DND_PASS_APPS, "");
        java.util.Set<String> packages = new java.util.LinkedHashSet<>();
        if (raw == null || raw.isEmpty()) return packages;
        for (String item : raw.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty()) packages.add(trimmed);
        }
        return packages;
    }

    public static void setDndPassApps(Context context, java.util.Set<String> packages) {
        StringBuilder builder = new StringBuilder();
        if (packages != null) {
            for (String item : packages) {
                if (item == null || item.trim().isEmpty()) continue;
                if (builder.length() > 0) builder.append(',');
                builder.append(item.trim());
            }
        }
        prefs(context).edit().putString(KEY_DND_PASS_APPS, builder.toString()).apply();
        publish(context);
    }

    public static boolean isDndPassApp(Context context, String packageName) {
        return packageName != null && getDndPassApps(context).contains(packageName);
    }

    public static int getDndMode(Context context) {
        return isLinkageEnabled(context) ? getDndPreference(context) : DND_OFF;
    }

    private static boolean isValidDndMode(int mode) {
        return mode == DND_OFF || mode == DND_BIDIRECTIONAL
                || mode == DND_PHONE_TO_WATCH || mode == DND_WATCH_TO_PHONE;
    }

    public static int getDndPreference(Context context) {
        int mode = prefs(context).getInt(KEY_DND_MODE, DND_OFF);
        return isValidDndMode(mode) ? mode : DND_OFF;
    }

    public static void setDndMode(Context context, int mode) {
        int safe = isValidDndMode(mode) ? mode : DND_OFF;
        prefs(context).edit().putInt(KEY_DND_MODE, safe).remove(KEY_DND_STATUS).apply();
    }

    public static String getLastDndSyncDir(Context context) {
        return prefs(context).getString(KEY_DND_LAST_DIR, "");
    }

    public static long getLastDndSyncTime(Context context) {
        SharedPreferences settings = prefs(context);
        return settings.getBoolean(KEY_DND_CONFIRMED, false)
                ? settings.getLong(KEY_DND_LAST_TIME, 0L) : 0L;
    }

    public static int getLastDndSyncState(Context context) {
        return prefs(context).getInt(KEY_DND_LAST_STATE, -1);
    }

    public static int getLastWatchDndState(Context context) {
        return prefs(context).getInt(KEY_DND_WATCH_STATE, -1);
    }

    public static boolean isPhoneDndActive(Context context) {
        int zen = Settings.Global.getInt(context.getContentResolver(), "zen_mode", -1);
        if (zen >= 0) return zen != 0;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return false;
        int filter = manager.getCurrentInterruptionFilter();
        return filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                && filter != NotificationManager.INTERRUPTION_FILTER_ALL;
    }

    public static boolean hasDndPolicyAccess(Context context) {
        try {
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            return nm != null && nm.isNotificationPolicyAccessGranted();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override public boolean onCreate() { return true; }

    /**
     * 解析调用方包名。
     *
     * <p>{@link #getCallingPackage()} 依赖调用方是否被记入 Provider 的调用栈，
     * 经 {@link ContentProviderClient#call} 进入时可能为空。此时退回按调用 UID
     * 反查包名，保证宿主白名单判定不会因 IPC 方式变化而失效。
     */
    private String resolveCaller(Context context) {
        String caller = getCallingPackage();
        if (caller != null) return caller;
        try {
            String[] packages = context.getPackageManager().getPackagesForUid(android.os.Binder.getCallingUid());
            return packages != null && packages.length > 0 ? packages[0] : null;
        } catch (RuntimeException error) {
            return null;
        }
    }

    @Override public synchronized Bundle call(String method, String arg, Bundle extras) {
        Bundle result = new Bundle();
        Context context = getContext();
        if (context == null || method == null) return result;
        String caller = resolveCaller(context);

        if ("com.miui.notification".equals(caller) && "catalog".equals(method) && extras != null) {
            int category = extras.getInt("category");
            if (category == FOCUS || category == MEDIA || category == CALL) {
                storeCatalog(category, extras);
            }
            return result;
        }

        if ("com.huawei.health".equals(caller)) {
            switch (method) {
                case "linkage_config":
                    result.putBoolean("enabled", isLinkageEnabled(context));
                    return result;
                case "status": {
                    if (!validPackage(arg)) return result;
                    if (cachedCatalog == null) cachedCatalog = list(context);
                    Source known = cachedCatalog.get(arg);
                    if (known == null && extras != null && extras.getBoolean("observed")) {
                        JSONObject group = readGroup(context, OBSERVED);
                        try {
                            // 满员淘汰最早入册的一条（JSONObject 用 LinkedHashMap
                            // 保插入序，keys().next() 即最旧），避免新发现被永久挡死。
                            while (group.length() >= 512) group.remove(group.keys().next());
                            group.put(arg, extras.getString("label", arg));
                            prefs(context).edit().putString("catalog." + OBSERVED, group.toString()).apply();
                            cachedCatalog = null;
                        } catch (JSONException ignored) { }
                    }
                    result.putBoolean("liveEnabled", isLinkageEnabled(context) && isLiveEnabled(context));
                    result.putBoolean("syncAllFocus", isSyncAllFocus(context));
                    result.putBoolean("syncMedia", isSyncMedia(context));
                    result.putBoolean("syncCall", isSyncCall(context));
                    result.putBoolean("probe", prefs(context).getBoolean("live.probe", false));
                    result.putInt("categories", known == null ? 0 : known.categories);
                    // 生效态：全部应用模式下显式关闭=屏蔽，仅选中模式下才要求显式开启。
                    result.putBoolean("enabled", effectiveEnabled(context, arg));
                    return result;
                }
                case "calendar_config":
                    result.putBoolean("enabled", isLinkageEnabled(context) && isCalendarAlarmEnabled(context));
                    return result;
                case "battery_config":
                    result.putBoolean("battery_enabled", isBatteryEnabled(context));
                    result.putBoolean("watch_low_enabled", isBatteryWatchLowEnabled(context));
                    result.putInt("watch_low_threshold", getBatteryWatchLowThreshold(context));
                    result.putBoolean("watch_charged_enabled", isBatteryWatchChargedEnabled(context));
                    result.putInt("watch_charged_threshold", getBatteryWatchChargedThreshold(context));
                    result.putBoolean("phone_low_enabled", isBatteryPhoneLowEnabled(context));
                    result.putInt("phone_low_threshold", getBatteryPhoneLowThreshold(context));
                    result.putBoolean("phone_full_enabled", isBatteryPhoneFullEnabled(context));
                    return result;
                case "sleep_config":
                    result.putBoolean("linkage_enabled", isLinkageEnabled(context));
                    result.putBoolean("sleep_dnd_on_sleep", isSleepDndOnSleep(context));
                    result.putBoolean("sleep_dnd_off_on_wake", isSleepDndOffOnWake(context));
                    result.putBoolean("sleep_pause_media", isSleepPauseMedia(context));
                    return result;
                case "dnd_config":
                    result.putInt("mode", getDndMode(context));
                    result.putLong("request", prefs(context).getLong(KEY_DND_REQUEST, 0));
                    result.putStringArray("passApps", getDndPassApps(context).toArray(new String[0]));
                    return result;
                case "begin_watch_write":
                    if (sendsToWatch(getDndMode(context)) && validDndState(arg)) {
                        expectedWatch = Integer.parseInt(arg);
                        watchEchoUntil = SystemClock.elapsedRealtime() + 3_000;
                        result.putBoolean("allowed", true);
                        putDndStatus(context, "watch_pending");
                    }
                    return result;
                case "end_watch_write":
                    expectedWatch = -1;
                    return result;
                case "phone_changed":
                    if (validDndState(arg)) {
                        int observed = Integer.parseInt(arg);
                        if (expectedPhone == observed && SystemClock.elapsedRealtime() <= phoneEchoUntil) {
                            result.putBoolean("echo", true);
                        } else {
                            expectedPhone = -1;
                        }
                    }
                    return result;
                case "watch_changed":
                    if (isLinkageEnabled(context) && validDndState(arg)) {
                        int state = Integer.parseInt(arg);
                        int previous = getLastWatchDndState(context);
                        prefs(context).edit().putInt(KEY_DND_WATCH_STATE, state).apply();
                        // 回声一次性：吞掉第一条匹配回报即失效，别把后续真实开关也吞了。
                        boolean echo = expectedWatch == state && SystemClock.elapsedRealtime() <= watchEchoUntil;
                        if (echo) {
                            expectedWatch = Integer.MIN_VALUE;
                            return result;
                        }
                        if (SystemClock.elapsedRealtime() > watchEchoUntil) expectedWatch = Integer.MIN_VALUE;
                        if (!sendsToPhone(getDndMode(context))) return result;
                        // 不查勿扰授权：应用走通知监听器的 requestInterruptionFilter，无需授权。
                        if (previous != state || isPhoneDndActive(context) != (state == 1)) {
                            expectedPhone = state;
                            phoneEchoUntil = SystemClock.elapsedRealtime() + 2_000;
                            result.putBoolean("apply", true);
                        }
                    }
                    return result;
                case "report_watch_dnd":
                    if (validDndState(arg) && sendsToPhone(getDndMode(context))) {
                        recordDndSync(context, "watch_to_phone", Integer.parseInt(arg));
                    }
                    return result;
                case "report_phone_dnd":
                    if (validDndState(arg) && sendsToWatch(getDndMode(context))) {
                        recordDndSync(context, "phone_to_watch", Integer.parseInt(arg));
                    }
                    return result;
                case "report_phone_guard":
                    if (validDndState(arg) && sendsToWatch(getDndMode(context))) {
                        prefs(context).edit()
                                .putString(KEY_DND_LAST_DIR, "phone_guard")
                                .putBoolean(KEY_DND_CONFIRMED, true)
                                .putLong(KEY_DND_LAST_TIME, System.currentTimeMillis())
                                .putInt(KEY_DND_LAST_STATE, Integer.parseInt(arg))
                                .putString(KEY_DND_STATUS, "watch_dsoftbus_guard")
                                .apply();
                    }
                    return result;
                case "watch_apply_failed":
                    expectedPhone = -1;
                    putDndStatus(context, "phone_failed");
                    return result;
                case "dnd_status":
                    if (arg != null && sendsToWatch(getDndMode(context))) putDndStatus(context, arg);
                    return result;
                default:
                    return result;
            }
        }
        return result;
    }

    private static boolean validDndState(String value) {
        return "0".equals(value) || "1".equals(value);
    }

    private static void putDndStatus(Context context, String status) {
        prefs(context).edit().putString(KEY_DND_STATUS, status).apply();
    }

    private static void recordDndSync(Context context, String direction, int state) {
        prefs(context).edit().putString(KEY_DND_LAST_DIR, direction)
                .putBoolean(KEY_DND_CONFIRMED, true)
                .putLong(KEY_DND_LAST_TIME, System.currentTimeMillis())
                .putInt(KEY_DND_LAST_STATE, state)
                .remove(KEY_DND_STATUS)
                .apply();
    }

    private void storeCatalog(int category, Bundle extras) {
        ArrayList<String> packages = extras.getStringArrayList("packages");
        ArrayList<String> labels = extras.getStringArrayList("labels");
        if (packages == null || labels == null || packages.size() != labels.size()
                || packages.isEmpty() || packages.size() > 512) return;
        JSONObject group = new JSONObject();
        for (int i = 0; i < packages.size(); i++) {
            String pkg = packages.get(i);
            String label = labels.get(i);
            if (!validPackage(pkg) || label == null || label.length() > 120) continue;
            try {
                group.put(pkg, label);
            } catch (JSONException ignored) { }
        }
        if (group.length() > 0 && getContext() != null) {
            prefs(getContext()).edit().putString("catalog." + category, group.toString()).apply();
            cachedCatalog = null;
        }
    }

    private static boolean validPackage(String name) {
        return name != null && name.length() <= 180 && name.matches("[A-Za-z][A-Za-z0-9_.]+");
    }

    @Override public Cursor query(Uri uri, String[] p, String s, String[] a, String sort) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
