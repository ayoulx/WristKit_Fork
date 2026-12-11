package dev.wristkit.wristlive;

import dev.wristkit.LinkageDiagnostics;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Process;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.Html;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import dev.wristkit.PlatformProfile;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

final class XiaomiLiveRelay {
    private static final String TAG = "FitWristLive";
    private static final int MAX_ACTIVE = 16;

    private static final Pattern INLINE_FORMAT = Pattern.compile(
            "(?i)</?(?:font|span|strong|b|em|i|u|br)(?=\\s|/?>)[^>]*>");
    private static final Pattern NUMERIC_SERVICE_ID = Pattern.compile("\\d{6,}");
    private static final long ENDING_SOON_MS = 60_000L;
    private static final long MAX_TIMER_MS = 7L * 24 * 60 * 60 * 1000;
    private static final long FLUID_GRACE_MS = 15_000L;
    private static final long SHELL_FALLBACK_MS = 4_000L;

    private static final String RENDER_PREFIX = "render:";

    private static final String RENDER_SOURCE = "com.coloros.sceneservice";

    private final Handler timerUpdates = new Handler(Looper.getMainLooper());
    private final Object handler;
    private final Method forward;
    private final Map<String, ActiveEntry> active = new LinkedHashMap<>();
    private final Map<String, String> fluidKeys = new LinkedHashMap<>();
    private final Map<String, JSONObject> pendingFluid = new LinkedHashMap<>();
    private ActiveEntry lastFluidEntry;
    private String pendingViewText;
    private final Map<String, Integer> pendingViewProgress = new LinkedHashMap<>();
    private int pendingViewProgressValue = -1;
    private final Map<String, String> pendingViewBySid = new LinkedHashMap<>();
    private final Map<String, Long> pendingViewAt = new LinkedHashMap<>();
    private final Map<String, Long> pendingViewLogAt = new LinkedHashMap<>();
    private final Map<String, String> renderKeys = new LinkedHashMap<>();
    private final Map<String, Runnable> renderFinishes = new LinkedHashMap<>();
    private Context hostContext;
    private final Map<String, Long> viewActivity = new LinkedHashMap<>();

    private static volatile Bundle pushed;

    static void applyPushed(Bundle config) {
        if (config == null) return;
        pushed = new Bundle(config);
        String profiles = config.getString("profiles");
        if (profiles != null && !profiles.isEmpty()) applyDynamicProfiles(profiles);
        Context host = currentAppContext();
        if (host != null) cacheSettings(host, "push", config);
    }

    private static final java.util.Map<String, String[]> DYNAMIC_PROFILES =
            new java.util.HashMap<>();

    static void applyDynamicProfiles(String json) {
        if (json == null || json.isEmpty()) return;
        try {
            JSONObject root = new JSONObject(json);
            java.util.Map<String, String[]> table = new java.util.HashMap<>();
            java.util.Iterator<String> sids = root.keys();
            while (sids.hasNext()) {
                String sid = sids.next();
                JSONObject card = root.optJSONObject(sid);
                if (card == null) continue;
                String title = card.optString("t", "");
                String body = card.optString("b", "");
                String progress = card.optString("p", "");
                if (title.isEmpty() && body.isEmpty() && progress.isEmpty()) continue;
                table.put(sid, new String[]{title, body, progress});
            }
            if (table.isEmpty()) return;
            DYNAMIC_PROFILES.clear();
            DYNAMIC_PROFILES.putAll(table);
            Log.i(TAG, "dynamic profiles loaded cards=" + table.size());
        } catch (JSONException | RuntimeException error) {
            Log.w(TAG, "dynamic profiles parse failed", error);
        }
    }

    private static final class ActiveEntry {
        final String key;
        final String event;
        StatusBarNotification source;
        String lastSignature;
        long lastSentAt;
        Runnable timerUpdate;
        Runnable pendingFinish;
        String fluidTitle;
        String fluidBody;
        long fluidEndAt;
        int fluidProgress = -1;
        long lastClockMs;
        boolean countingUp;
        long countStart;
        boolean ticker;

        ActiveEntry(String key, String event, StatusBarNotification source, String signature, long sentAt) {
            this.key = key;
            this.event = event;
            this.source = source.clone();
            this.lastSignature = signature;
            this.lastSentAt = sentAt;
        }
    }

    XiaomiLiveRelay(Object handler, Method forward) {
        this.handler = handler;
        this.forward = forward;
    }

    boolean post(Context host, StatusBarNotification notification) throws ReflectiveOperationException {
        if (host != null) hostContext = host;
        String source = notification.getPackageName();
        Notification originalNotice = notification.getNotification();
        Bundle original = originalNotice.extras;
        if (original == null
                || !Process.myUserHandle().equals(notification.getUser())
                || originalNotice.visibility == Notification.VISIBILITY_SECRET
                || (originalNotice.flags & Notification.FLAG_GROUP_SUMMARY) != 0) {
            remove(notification);
            return false;
        }

        String payload = original.getString("miui.focus.param");
        boolean promoted = Build.VERSION.SDK_INT >= 36
                && (originalNotice.flags & Notification.FLAG_PROMOTED_ONGOING) != 0;
        boolean media = original.containsKey(Notification.EXTRA_MEDIA_SESSION);
        boolean call = Notification.CATEGORY_CALL.equals(originalNotice.category);
        if (PlatformProfile.isSystemClockPackage(source) && !media
                && isAlarmLike(originalNotice, original)) {
            LinkageDiagnostics.mark("LIVE_ALARM_SKIPPED");
            remove(notification);
            return false;
        }
        boolean fluid = hasColorosFluidMarker(original) || taggedServiceId(notification) != null;
        boolean focusLike = payload != null || promoted || fluid;
        if (!focusLike && !media && !call) {
            remove(notification);
            return false;
        }

        boolean isFocus = focusLike;
        String gatePkg = source;
        if (RENDER_SOURCE.equals(source)) {
            String gateSid = fluidServiceId(notification);
            if (gateSid == null) gateSid = taggedServiceId(notification);
            String real = gateSid == null ? null : renderSourceMap.get(gateSid);
            if (real != null) gatePkg = real;
        }
        Bundle observed = new Bundle();
        if (isFocus) {
            observed.putBoolean("observed", true);
            observed.putString("label", appLabel(host, gatePkg));
        }
        Bundle settings;
        try {
            settings = resolveSettings(host, gatePkg, observed);
            if (settings == null) {
                LinkageDiagnostics.mark("LIVE_PROVIDER_UNAVAILABLE");
                Log.w(TAG, "Settings provider unreachable from " + Process.myPid());
                return false;
            }
        } catch (Throwable t) {
            LinkageDiagnostics.failure("LIVE_SETTINGS_UNAVAILABLE", t);
            Log.w(TAG, "Failed to query SourceSettings", t);
            return false;
        }
        if (!settings.getBoolean("liveEnabled", false)) {
            remove(notification);
            return false;
        }
        LinkageDiagnostics.mark("LIVE_SOURCE_OBSERVED");
        if (settings.getBoolean("probe", false)) {
            Log.i(TAG, "probe reachable src=" + gatePkg + " live=" + settings.getBoolean("liveEnabled", false));
        }
        boolean pkgEnabled = settings.getBoolean("enabled", false);
        boolean syncAllFocus = settings.getBoolean("syncAllFocus", false);
        boolean syncMedia = settings.getBoolean("syncMedia", false);
        boolean syncCall = settings.getBoolean("syncCall", false);
        int categories = settings.getInt("categories", 0);

        boolean allowFocus = focusLike && pkgEnabled;
        boolean allowMedia = media && syncMedia && (pkgEnabled || (categories & SourceSettings.MEDIA) != 0);
        boolean allowCall = call && syncCall && (pkgEnabled || (categories & SourceSettings.CALL) != 0);

        if (!allowFocus && !allowMedia && !allowCall) {
            if (settings.getBoolean("probe", false)) {
                Log.i(TAG, "probe filtered src=" + gatePkg + " focus=" + focusLike
                        + " media=" + media + " call=" + call
                        + " pkg=" + pkgEnabled + " all=" + syncAllFocus);
            }
            LinkageDiagnostics.mark("LIVE_SOURCE_FILTERED");
            remove(notification);
            return false;
        }
        if (settings.getBoolean("probe", false)) {
            Log.i(TAG, "probe accepted src=" + source + " focus=" + focusLike
                    + " media=" + media + " call=" + call);
        }

        JSONObject model = parseFocusModel(payload);
        long remaining = PlatformProfile.isSystemClockPackage(source) ? timerRemaining(model) : -1;
        if (remaining == 0) {
            remove(notification);
            return true;
        }

        ParsedContent parsed = extractContent(host, source, original, model);
        android.media.session.MediaController mediaController = null;
        if (media) {
            try {
                Object token = original.getParcelable(Notification.EXTRA_MEDIA_SESSION);
                if (token instanceof android.media.session.MediaSession.Token sessionToken) {
                    mediaController = new android.media.session.MediaController(host, sessionToken);
                }
            } catch (RuntimeException ignored) {
            }
        }
        String earlyFluidId = fluidServiceId(notification);
        boolean fluidSource = earlyFluidId != null || taggedServiceId(notification) != null;
        if (parsed.body.isEmpty() && parsed.title.isEmpty() && !fluidSource) {
            LinkageDiagnostics.mark("LIVE_SOURCE_EMPTY");
            return false;
        }
        String title = remaining > 0 ? "时钟倒计时"
                : parsed.title.isEmpty() ? appLabel(host, source) : parsed.title;
        String body = remaining > 0 ? endAtText(System.currentTimeMillis() + remaining)
                : parsed.body.isEmpty() ? title : parsed.body;
        String capsuleTitle = remaining > 0 ? title : parsed.capsuleTitle.isEmpty() ? title : parsed.capsuleTitle;
        String capsuleBody = remaining > 0 ? body : parsed.capsuleBody.isEmpty() ? body : parsed.capsuleBody;
        int progress = remaining > 0 || isTaobaoTakeout(source, model) ? -1 : parsed.progress;
        if (mediaController != null) {
            MediaCardInfo info = readMediaCard(mediaController);
            if (info != null) {
                if (info.title != null && !info.title.isEmpty()) {
                    title = info.title;
                    capsuleTitle = info.title;
                }
                if (info.body != null && !info.body.isEmpty()) {
                    body = info.body;
                    capsuleBody = info.body;
                }
                if (info.progress >= 0) progress = info.progress;
            }
        }

        String key = cardKey(notification);
        String fluidId = earlyFluidId;
        if (fluidId == null) fluidId = taggedServiceId(notification);
        if (fluidId != null) {
            fluidKeys.put(fluidId, key);
            learnRenderSource(fluidId, source);
            String renderKey = renderKeys.remove(fluidId);
            if (renderKey != null) {
                ActiveEntry renderEntry = active.remove(renderKey);
                if (renderEntry != null) {
                    cancelPendingFinish(renderEntry);
                    Log.i(TAG, "render card superseded by notification sid=" + fluidId
                            + " -> key=" + key);
                }
            }
        }
        FluidText fluidText = fluidId == null ? null : pendingFluidText(fluidId);
        if (fluidText != null) {
            title = fluidText.title;
            body = fluidText.body;
            capsuleTitle = fluidText.title;
            capsuleBody = fluidText.body;
            progress = fluidText.progress;
        }
        if (isShellTitle(title) || isShellTitle(capsuleTitle)) {
            String staged = fluidId == null ? null : pendingViewBySid.get(fluidId);
            String[] parts = staged == null ? null : splitViewText(staged);
            if (parts != null && !parts[0].isEmpty()) {
                title = parts[0];
                capsuleTitle = parts[0];
                if (!parts[1].isEmpty()) {
                    body = parts[1];
                    capsuleBody = parts[1];
                }
                Log.i(TAG, "shell replaced by rendered text title=" + parts[0] + " clock=" + parts[1]);
            } else {
                String label = appLabel(host, source);
                if (label.isEmpty() || label.contains(".")) label = "实况";
                title = label;
                capsuleTitle = label;
                body = "";
                capsuleBody = "";
                Log.i(TAG, "shell placeholder label=" + label + " sid=" + fluidId);
            }
        }
        String signature = new org.json.JSONArray()
                .put(title).put(body).put(capsuleTitle).put(capsuleBody).put(progress).toString();
        long now = SystemClock.elapsedRealtime();
        ActiveEntry entry = active.get(key);
        if (entry == null) {
            String mapped = fluidText == null ? null : eventForEntity(fluidText.entity);
            String event = mapped != null ? mapped
                    : remaining > 0 ? "DELIVERY"
                    : classify(source, model.optString("business"), title, body, media, call);
            evictIfFull();
            send(notification, event, title, body, capsuleTitle, capsuleBody, progress, 0);
            entry = new ActiveEntry(key, event, notification, signature, now);
            if (remaining > 0) entry.ticker = true;
            if (fluidText != null) {
                entry.fluidTitle = fluidText.title;
                entry.fluidBody = fluidText.body;
                entry.fluidEndAt = fluidText.endAt;
            }
            active.put(key, entry);
            if (mediaController != null) {
                scheduleMediaRefresh(host, key, entry, mediaController);
            }
            if (fluid) {
                lastFluidEntry = entry;
                String stagedSid = fluidId == null ? null : pendingViewBySid.remove(fluidId);
                String staged = stagedSid != null ? stagedSid : pendingViewText;
                if (staged != null) {
                    pendingViewText = null;
                    int stagedProgress = fluidId == null
                            ? pendingViewProgressValue
                            : pendingViewProgress.getOrDefault(fluidId, -1);
                    applyViewText(staged, fluidId, stagedProgress);
                }
            }
        } else {
            if (fluid) lastFluidEntry = entry;
            if (entry.fluidTitle != null) {
                title = entry.fluidTitle;
                body = entry.fluidBody;
                capsuleTitle = entry.fluidTitle;
                capsuleBody = entry.fluidBody;
                signature = new org.json.JSONArray()
                        .put(title).put(body).put(capsuleTitle).put(capsuleBody).put(progress).toString();
            }
            if (entry.timerUpdate != null || entry.ticker || remaining > 0 || fluid) {
                entry.source = notification.clone();
            }
            cancelPendingFinish(entry);
            if (signature.equals(entry.lastSignature)) {
                cancelTimerUpdate(entry);
                scheduleTicker(host, entry, remaining);
                return true;
            }
            send(notification, entry.event, title, body, capsuleTitle, capsuleBody, progress, 1);
            entry.lastSignature = signature;
            entry.lastSentAt = now;
        }
        cancelTimerUpdate(entry);
        scheduleTicker(host, entry, remaining);
        return true;
    }

    private void scheduleTicker(Context host, ActiveEntry entry, long remaining) {
        if (remaining > 0) {
            entry.ticker = true;
            scheduleTimerUpdate(host, entry, remaining);
            return;
        }
        if (entry.ticker) scheduleFluidRefresh(entry);
    }

    private static final Pattern CLOCK = Pattern.compile("^\\d{1,2}:\\d{2}(:\\d{2})?$");

    private ActiveEntry findByPackage(String pkg) {
        if (pkg != null && !pkg.isEmpty()) {
            for (ActiveEntry entry : active.values()) {
                if (entry.source == null) continue;
                if (pkg.equals(entry.source.getPackageName())) return entry;
            }
        }
        if (lastFluidEntry != null && active.get(lastFluidEntry.key) == lastFluidEntry) {
            return lastFluidEntry;
        }
        return null;
    }

    private void applyViewText(String raw, String serviceId, int progress) {
        ensureRenderMapRestored();
        String[] parts = splitViewText(raw);
        if (parts == null) return;
        String title = parts[0];
        String clock = parts[1];

        ActiveEntry entry = null;
        boolean strict = serviceId != null && !serviceId.isEmpty();
        if (strict) {
            pendingViewProgress.put(serviceId, progress);
            if (pendingViewProgress.size() > 16) pendingViewProgress.clear();
            String key = fluidKeys.get(serviceId);
            if (key == null) key = renderKeys.get(serviceId);
            if (key != null) entry = active.get(key);
            if (entry == null || active.get(entry.key) != entry) {
                long nowHeld = SystemClock.elapsedRealtime();
                Long heldSince = pendingViewAt.get(serviceId);
                if (heldSince == null) {
                    heldSince = nowHeld;
                    pendingViewAt.put(serviceId, heldSince);
                }
                pendingViewBySid.put(serviceId, raw);
                if (pendingViewBySid.size() > 8) {
                    pendingViewBySid.clear();
                    pendingViewAt.clear();
                    pendingViewLogAt.clear();
                }
                ActiveEntry fallback = lastFluidEntry;
                boolean adoptable = fallback != null
                        && active.get(fallback.key) == fallback
                        && (fallback.fluidTitle == null || fallback.fluidTitle.isEmpty());
                if (nowHeld - heldSince >= SHELL_FALLBACK_MS && adoptable) {
                    Log.i(TAG, "view text adopted sid=" + serviceId + " -> key=" + fallback.key
                            + " raw=" + raw);
                    pendingViewBySid.remove(serviceId);
                    pendingViewAt.remove(serviceId);
                    entry = fallback;
                } else if (!adoptable) {
                    boolean mediaCard = looksLikeMedia(raw);
                    if (mediaCard && !mediaLiveAllowed(serviceId)) {
                        Long lastLog = pendingViewLogAt.get(serviceId);
                        if (lastLog == null || nowHeld - lastLog >= 60_000L) {
                            pendingViewLogAt.put(serviceId, nowHeld);
                            Log.i(TAG, "media card skipped sid=" + serviceId + " raw=" + raw);
                        }
                        return;
                    }
                    if (!mediaCard && !renderAllowed(serviceId)) {
                        Long lastLog = pendingViewLogAt.get(serviceId);
                        if (lastLog == null || nowHeld - lastLog >= 60_000L) {
                            pendingViewLogAt.put(serviceId, nowHeld);
                            Log.i(TAG, "render card filtered by app list sid=" + serviceId
                                    + " source=" + renderSource(serviceId) + " raw=" + raw);
                        }
                        return;
                    }
                    entry = adoptRenderCard(serviceId);
                    if (entry == null) return;
                    pendingViewBySid.remove(serviceId);
                    pendingViewAt.remove(serviceId);
                } else {
                    Long lastLog = pendingViewLogAt.get(serviceId);
                    if (lastLog == null || nowHeld - lastLog >= 30_000L) {
                        pendingViewLogAt.put(serviceId, nowHeld);
                        Log.i(TAG, "view text held sid=" + serviceId + " raw=" + raw);
                    }
                    return;
                }
            }
        } else {
            pendingViewProgressValue = progress;
            entry = lastFluidEntry;
        }
        if (entry == null || active.get(entry.key) != entry) {
            pendingViewText = raw;
            Log.i(TAG, "view text staged sid=" + serviceId + " raw=" + raw);
            return;
        }
        if (strict) {
            pendingViewAt.remove(serviceId);
        }
        Log.i(TAG, "view text sid=" + serviceId + " raw=" + raw + " -> key=" + entry.key
                + " current=" + entry.fluidTitle);
        if (entry.key.startsWith(RENDER_PREFIX)) {
            applyRenderText(entry, raw, progress);
            return;
        }
        long clockMs = clock.isEmpty() ? 0L : clockMillis(clock);
        String resolved = title.isEmpty()
                ? (isShellTitle(entry.fluidTitle) ? "" : entry.fluidTitle) : title;
        if (resolved.isEmpty()) {
            if (clockMs == 0L) return;
            resolved = "计时";
        }
        long now = SystemClock.elapsedRealtime();
        String current = entry.fluidTitle == null ? "" : entry.fluidTitle;
        if (!current.isEmpty() && !current.equals(resolved) && !isShellTitle(current)) {
            Long currentAt = viewActivity.get(current);
            if (currentAt != null && now - currentAt < 6_000L) {
                viewActivity.put(resolved, now);
                return;
            }
        }
        viewActivity.put(resolved, now);
        boolean sameTitle = resolved.equals(entry.fluidTitle);
        boolean sameClock = Math.abs(clockMs - entry.lastClockMs) < 500L;
        if (sameTitle && sameClock && entry.fluidTitle != null) return;

        entry.fluidTitle = resolved;
        entry.fluidBody = "";
        if (clockMs > 0) {
            entry.ticker = true;
            if (entry.lastClockMs > 0 && clockMs + 500 < entry.lastClockMs) {
                entry.countingUp = false;
                entry.fluidEndAt = System.currentTimeMillis() + clockMs;
            } else if (entry.lastClockMs > 0 && clockMs > entry.lastClockMs + 500) {
                entry.countingUp = true;
                entry.countStart = System.currentTimeMillis() - clockMs;
                entry.fluidEndAt = 0L;
            } else if (entry.lastClockMs == 0) {
                entry.countingUp = false;
                entry.fluidEndAt = 0L;
            }
            entry.lastClockMs = clockMs;
        }
        String body = clockMs == 0 ? "" : timerSemanticText(entry);
        entry.fluidBody = body;
        String signature = new org.json.JSONArray()
                .put(resolved).put(body).put(resolved).put(body).put(progress).toString();
        if (signature.equals(entry.lastSignature)) {
            return;
        }
        try {
            send(entry.source, entry.event, resolved, body, resolved, body, progress, 1);
            entry.lastSentAt = SystemClock.elapsedRealtime();
            entry.lastSignature = signature;
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "Could not push rendered fluid text", error);
            return;
        }
        pendingViewText = null;
        cancelTimerUpdate(entry);
        if (entry.ticker) scheduleFluidRefresh(entry);
        Log.i(TAG, "Fluid rendered text applied title=" + resolved + " clock=" + clock
                + (entry.countingUp ? " up" : " down"));
    }

    private ActiveEntry adoptRenderCard(String serviceId) {
        String existingKey = renderKeys.get(serviceId);
        if (existingKey != null) {
            ActiveEntry existing = active.get(existingKey);
            if (existing != null && active.get(existing.key) == existing) return existing;
            renderKeys.remove(serviceId);
        }
        StatusBarNotification carrier = renderCarrier(serviceId);
        if (carrier == null) {
            Log.w(TAG, "render card carrier unavailable sid=" + serviceId);
            return null;
        }
        if (active.size() >= MAX_ACTIVE) {
            String oldest = active.keySet().iterator().next();
            ActiveEntry victim = active.remove(oldest);
            if (victim != null && victim.source != null) {
                String sid = victim.source.getTag();
                if (sid != null) renderKeys.remove(sid);
            }
        }
        String key = RENDER_PREFIX + serviceId;
        String forced = forcedEvents.get(serviceId);
        String staged = pendingViewBySid.get(serviceId);
        String event = forced != null ? forced
                : staged != null
                ? classify(renderSource(serviceId), null, staged, "", false, false)
                : "DELIVERY";
        ActiveEntry created = new ActiveEntry(key, event, carrier, "", 0L);
        active.put(key, created);
        renderKeys.put(serviceId, key);
        Log.i(TAG, "render card created sid=" + serviceId + " source=" + renderSource(serviceId));
        return created;
    }

    private static String renderSource(String serviceId) {
        String learned = renderSourceMap.get(serviceId);
        if (learned != null) return learned;
        return RENDER_SOURCE;
    }

    private void ensureRenderMapRestored() {
        if (renderMapRestored) return;
        Context context = hostContext != null ? hostContext : currentAppContext();
        if (context != null) restoreRenderMap(context);
    }

    private static final java.util.Map<String, String> renderSourceMap = new LinkedHashMap<>();
    private static final java.util.Map<String, String> forcedEvents = new LinkedHashMap<>();
    private static final java.util.Set<String> observedOnce =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    static {
        renderSourceMap.put("536878631", "com.jingdong.app.mall");
    }

    private static volatile boolean renderMapRestored;

    private void learnRenderSource(String serviceId, String pkg) {
        if (serviceId == null || pkg == null || pkg.isEmpty()) return;
        if (RENDER_SOURCE.equals(pkg)) return;
        synchronized (renderSourceMap) {
            if (pkg.equals(renderSourceMap.get(serviceId))) return;
            renderSourceMap.put(serviceId, pkg);
        }
        try {
            Context context = hostContext != null ? hostContext : currentAppContext();
            if (context == null) return;
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences("linkage_cache", Context.MODE_PRIVATE);
            StringBuilder csv = new StringBuilder(prefs.getString("renderMap", ""));
            if (csv.length() > 0) csv.append(',');
            csv.append(serviceId).append(':').append(pkg);
            if (csv.length() > 8000) csv.setLength(0);
            prefs.edit().putString("renderMap", csv.toString()).apply();
        } catch (RuntimeException error) {
            Log.w(TAG, "renderMap persist failed", error);
        }
    }

    private static void restoreRenderMap(Context context) {
        if (renderMapRestored) return;
        renderMapRestored = true;
        try {
            String csv = context.getSharedPreferences("linkage_cache", Context.MODE_PRIVATE)
                    .getString("renderMap", "");
            if (csv == null || csv.isEmpty()) return;
            synchronized (renderSourceMap) {
                for (String pair : csv.split(",")) {
                    int sep = pair.indexOf(':');
                    if (sep <= 0 || sep == pair.length() - 1) continue;
                    renderSourceMap.putIfAbsent(pair.substring(0, sep), pair.substring(sep + 1));
                }
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "renderMap restore failed", error);
        }
    }

    private boolean renderAllowed(String serviceId) {
        String pkg = renderSource(serviceId);
        Context context = hostContext != null ? hostContext : currentAppContext();
        if (context == null) return true;
        try {
            Bundle settings = resolveSettings(context, pkg, null);
            if (settings == null) return true;
            return settings.getBoolean("liveEnabled", false) && settings.getBoolean("enabled", false);
        } catch (RuntimeException error) {
            return true;
        }
    }

    private void markObserved(String pkg) {
        markObserved(pkg, null);
    }

    private void markObserved(String pkg, String sid) {
        Context context = hostContext != null ? hostContext : currentAppContext();
        if (context == null || pkg == null || pkg.isEmpty()) return;
        if (RENDER_SOURCE.equals(pkg)) return;
        if (!observedOnce.add(pkg + (sid == null ? "" : "@" + sid))) return;
        String label = appLabel(context, pkg);
        Bundle observed = new Bundle();
        observed.putBoolean("observed", true);
        observed.putString("label", label);
        if (sid != null) observed.putString("sid", sid);
        Bundle result = SourceSettings.callHost(context, "status", pkg, observed);
        Log.i(TAG, "Observed pkg=" + pkg + " provider=" + (result != null ? "ok" : "unreachable"));
    }

    private static Context currentAppContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object app = activityThread.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return ((Context) app).getApplicationContext();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean isAlarmLike(Notification notice, Bundle extras) {
        if (Notification.CATEGORY_ALARM.equals(notice.category)) return true;
        String when = extras.getString("timerWhen");
        CharSequence text = notice.tickerText != null ? notice.tickerText : extras.getCharSequence(Notification.EXTRA_TEXT);
        String body = text == null ? "" : text.toString();
        return when == null && body.contains("闹钟");
    }

    private record MediaCardInfo(String title, String body, int progress) {}

    private static MediaCardInfo readMediaCard(android.media.session.MediaController controller) {
        try {
            android.media.MediaMetadata metadata = controller.getMetadata();
            String title = metadata == null ? null
                    : metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE);
            String artist = metadata == null ? null
                    : metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
            long duration = metadata == null ? 0
                    : metadata.getLong(android.media.MediaMetadata.METADATA_KEY_DURATION);
            long position = -1;
            android.media.session.PlaybackState state = controller.getPlaybackState();
            if (state != null && state.getState() == android.media.session.PlaybackState.STATE_PLAYING) {
                position = state.getPosition()
                        + (long) (SystemClock.elapsedRealtime() - state.getLastPositionUpdateTime());
            } else if (state != null && state.getPosition() > 0) {
                position = state.getPosition();
            }
            if (duration > 0 && position >= 0) position = Math.min(position, duration);
            int progress = duration > 0 && position >= 0
                    ? (int) Math.min(100, position * 100 / duration) : -1;
            String body;
            String time = position >= 0
                    ? formatClock(position) + (duration > 0 ? " / " + formatClock(duration) : "")
                    : "";
            String artistPart = artist == null || artist.isEmpty() ? "" : artist;
            body = artistPart.isEmpty() ? time : (time.isEmpty() ? artistPart : artistPart + " · " + time);
            return new MediaCardInfo(title, body, progress);
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static String formatClock(long ms) {
        long total = Math.max(0, ms / 1000);
        return String.format(java.util.Locale.ROOT, "%d:%02d", total / 60, total % 60);
    }

    private void scheduleMediaRefresh(Context host, String key, ActiveEntry entry,
                                      android.media.session.MediaController controller) {
        Runnable task = new Runnable() {
            String lastShown = entry.lastSignature;

            @Override public void run() {
                if (active.get(key) != entry) return;
                MediaCardInfo info = readMediaCard(controller);
                if (info != null) {
                    String title = info.title == null || info.title.isEmpty() ? entry.fluidTitle : info.title;
                    if (title == null) title = "";
                    String body = info.body == null ? "" : info.body;
                    int progress = info.progress;
                    String signature = new org.json.JSONArray()
                            .put(title).put(body).put(title).put(body).put(progress).toString();
                    if (!signature.equals(lastShown)) {
                        lastShown = signature;
                        entry.lastSignature = signature;
                        try {
                            send(entry.source, entry.event, title, body, title, body, progress, 1);
                        } catch (ReflectiveOperationException | RuntimeException error) {
                            Log.w(TAG, "Could not refresh media card", error);
                            return;
                        }
                    }
                }
                timerUpdates.postDelayed(this, 5_000L);
            }
        };
        timerUpdates.postDelayed(task, 5_000L);
    }

    private StatusBarNotification renderCarrier(String serviceId) {
        Context context = hostContext;
        if (context == null) return null;
        String pkg = renderSource(serviceId);
        try {
            android.content.pm.ApplicationInfo info =
                    context.getPackageManager().getApplicationInfo(pkg, 0);
            Notification carrier = new Notification();
            carrier.when = System.currentTimeMillis();
            carrier.icon = info.icon;
            try {
                java.lang.reflect.Field smallIconField =
                        Notification.class.getDeclaredField("mSmallIcon");
                smallIconField.setAccessible(true);
                smallIconField.set(carrier,
                        android.graphics.drawable.Icon.createWithResource(pkg, info.icon));
            } catch (Throwable ignored) {
            }
            carrier.flags |= Notification.FLAG_ONGOING_EVENT;
            int id = Math.abs(serviceId.hashCode());
            return new StatusBarNotification(
                    pkg, pkg, id, serviceId,
                    info.uid, info.uid, 0, carrier, Process.myUserHandle(),
                    System.currentTimeMillis());
        } catch (Throwable error) {
            Log.w(TAG, "render carrier failed for " + pkg, error);
            return null;
        }
    }

    private static boolean looksLikeMedia(String raw) {
        if (raw == null) return false;
        int clocks = 0;
        for (String piece : raw.split("\\|")) {
            if (CLOCK.matcher(piece.trim()).matches() && ++clocks >= 2) return true;
        }
        return false;
    }

    private boolean mediaLiveAllowed(String serviceId) {
        Bundle config = pushed;
        if (config != null) {
            if (config.getBoolean("syncMedia", false)) return true;
            java.util.List<String> enabled = enabledList(config);
            if (enabled != null) {
                for (String pkg : SourceSettings.mediaPackages()) {
                    if (enabled.contains(pkg)) return true;
                }
                String pkg = renderSource(serviceId);
                if (!pkg.isEmpty() && enabled.contains(pkg)) return true;
            }
            return false;
        }
        Context context = hostContext;
        if (context == null) return false;
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences("linkage_cache", Context.MODE_PRIVATE);
            if (prefs.getBoolean("syncMedia", false)) return true;
            for (String pkg : SourceSettings.mediaPackages()) {
                if (prefs.getBoolean("enabled." + pkg, false)) return true;
            }
            String pkg = renderSource(serviceId);
            return !pkg.isEmpty() && prefs.getBoolean("enabled." + pkg, false);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void applyRenderText(ActiveEntry entry, String raw, int progress) {
        if (raw == null) return;
        String sid = entry.key.substring(RENDER_PREFIX.length());
        if (!looksLikeMedia(raw) && !renderAllowed(sid)) {
            cancelRenderFinish(sid);
            finishRenderCard(sid);
            return;
        }
        cancelRenderFinish(sid);
        java.util.List<String> parts = new java.util.ArrayList<>(4);
        int mediaProgress = -1;
        String lastClock = null;
        for (String piece : raw.split("\\|")) {
            String item = piece.trim();
            if (item.isEmpty()) continue;
            if (CLOCK.matcher(item).matches()) {
                if (lastClock != null) {
                    int cur = clockSeconds(lastClock);
                    int total = clockSeconds(item);
                    if (cur >= 0 && total > 0) mediaProgress = Math.min(100, cur * 100 / total);
                    lastClock = null;
                } else {
                    lastClock = item;
                }
                continue;
            }
            if (parts.contains(item)) continue;
            parts.add(item);
            if (parts.size() >= 2) break;
        }
        if (parts.isEmpty() && lastClock == null) return;
        String title = parts.isEmpty() ? "计时" : parts.get(0);
        String body = parts.size() > 1 ? parts.get(1) : (lastClock != null ? lastClock : "");
        if (progress < 0) progress = mediaProgress;
        if (progress < 0) progress = estimateStepProgress(raw);
        String signature = new org.json.JSONArray()
                .put(title).put(body).put(title).put(body).put(progress).toString();
        if (signature.equals(entry.lastSignature)) return;
        boolean first = entry.lastSignature.isEmpty();
        try {
            send(entry.source, entry.event, title, body, title, body, progress, first ? 0 : 1);
        } catch (ReflectiveOperationException | RuntimeException error) {
            Log.w(TAG, "render card push failed sid=" + entry.key, error);
            return;
        }
        entry.fluidTitle = title;
        entry.fluidBody = body;
        entry.lastSignature = signature;
        entry.lastSentAt = SystemClock.elapsedRealtime();
        Log.i(TAG, "render card applied title=" + title + " body=" + body
                + (progress >= 0 ? " progress=" + progress : ""));
        if (progress >= 100 && !looksLikeMedia(raw)) {
            scheduleRenderFinish(sid);
        }
    }

    private void scheduleRenderFinish(String serviceId) {
        if (serviceId == null || !renderKeys.containsKey(serviceId)) return;
        cancelRenderFinish(serviceId);
        Runnable task = () -> {
            renderFinishes.remove(serviceId);
            finishRenderCard(serviceId);
        };
        renderFinishes.put(serviceId, task);
        timerUpdates.postDelayed(task, 15_000L);
    }

    private void cancelRenderFinish(String serviceId) {
        Runnable pending = renderFinishes.remove(serviceId);
        if (pending != null) timerUpdates.removeCallbacks(pending);
    }

    private void finishRenderCard(String serviceId) {
        String key = renderKeys.remove(serviceId);
        forcedEvents.remove(serviceId);
        if (key == null) return;
        ActiveEntry entry = active.get(key);
        if (entry == null) return;
        try {
            if (entry.source != null) send(entry.source, entry.event,
                    entry.fluidTitle == null ? "" : entry.fluidTitle, "", "", "", -1, 2);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        cancelTimerUpdate(entry);
        active.remove(key);
        if (lastFluidEntry == entry) lastFluidEntry = null;
        Log.i(TAG, "render card finished sid=" + serviceId);
    }

    private static boolean isShellTitle(String title) {
        if (title == null || title.isEmpty()) return true;
        return title.contains("正在运行") || title.contains("点击查看详情")
                || title.contains("停止应用");
    }

    private static String[] splitViewText(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String clock = "";
        StringBuilder titleBuf = new StringBuilder();
        for (String part : raw.split("\\|")) {
            String item = part.trim();
            if (item.isEmpty()) continue;
            if (CLOCK.matcher(item).matches()) {
                if (clock.isEmpty()) clock = item;
            } else if (!titleBuf.toString().contains(item)) {
                if (titleBuf.length() > 0) titleBuf.append(' ');
                titleBuf.append(item);
            }
        }
        String title = titleBuf.toString().trim();
        if (clock.isEmpty() && title.isEmpty()) return null;
        return new String[]{title, clock};
    }

    private static long clockMillis(String clock) {
        long total = 0L;
        try {
            for (String part : clock.split(":")) total = total * 60L + Integer.parseInt(part);
        } catch (NumberFormatException error) {
            return 0L;
        }
        return total * 1000L;
    }

    private static int clockSeconds(String clock) {
        if (clock == null || clock.isEmpty()) return -1;
        int total = 0;
        try {
            for (String part : clock.split(":")) total = total * 60 + Integer.parseInt(part.trim());
        } catch (NumberFormatException error) {
            return -1;
        }
        return total;
    }

    private void rememberPending(String id, JSONObject card) {        if (pendingFluid.size() > 8) pendingFluid.clear();
        pendingFluid.put(id, card);
    }

    private FluidText pendingFluidText(String id) {
        JSONObject card = pendingFluid.get(id);
        if (card == null) return null;
        FluidText text = FluidText.parse(card);
        if (text != null) pendingFluid.remove(id);
        return text;
    }

    private void scheduleFluidRefresh(ActiveEntry entry) {
        cancelTimerUpdate(entry);
        if (entry.countingUp) {
            return;
        }
        long remaining = entry.fluidEndAt - System.currentTimeMillis();
        if (remaining <= 0) return;
        entry.timerUpdate = () -> {
            if (active.get(entry.key) != entry) return;
            String title = entry.fluidTitle == null ? "" : entry.fluidTitle;
            String body = timerSemanticText(entry);
            if (!body.isEmpty()) {
                String signature = new org.json.JSONArray()
                        .put(title).put(body).put(title).put(body).put(-1).toString();
                if (!signature.equals(entry.lastSignature)) {
                    try {
                        send(entry.source, entry.event, title, body, title, body, -1, 1);
                        entry.lastSignature = signature;
                        entry.lastSentAt = SystemClock.elapsedRealtime();
                        Log.i(TAG, "Fluid semantic tick title=" + title + " body=" + body);
                    } catch (ReflectiveOperationException | RuntimeException error) {
                        Log.w(TAG, "Could not refresh fluid countdown", error);
                    }
                }
            }
            if (entry.fluidEndAt > System.currentTimeMillis()) scheduleFluidRefresh(entry);
        };
        long delay = remaining > ENDING_SOON_MS ? remaining - ENDING_SOON_MS : remaining;
        timerUpdates.postDelayed(entry.timerUpdate, delay);
    }

    private static String fluidServiceId(StatusBarNotification notification) {
        if (notification == null) return null;
        Bundle extras = notification.getNotification() == null
                ? null : notification.getNotification().extras;
        if (extras != null) {
            try {
                Object value = extras.get("op_fluid_serviceId");
                if (value != null) return String.valueOf(value);
            } catch (RuntimeException ignored) {
            }
        }
        String tag = notification.getTag();
        return tag != null && NUMERIC_SERVICE_ID.matcher(tag).matches() ? tag : null;
    }

    private static String taggedServiceId(StatusBarNotification notification) {
        if (notification == null) return null;
        String tag = notification.getTag();
        return tag != null && NUMERIC_SERVICE_ID.matcher(tag).matches() ? tag : null;
    }

    private Bundle resolveSettings(Context host, String source, Bundle observed) {
        Bundle config = pushed;
        if (config != null) {
            LinkageDiagnostics.mark("LIVE_SETTINGS_PUSHED");
            return perSource(config, source);
        }
        Bundle fresh = SourceSettings.callHost(host, "status", source, observed);
        if (fresh != null) {
            cacheSettings(host, source, fresh);
            return fresh;
        }
        Bundle cached = cachedSettings(host, source);
        if (cached != null) {
            LinkageDiagnostics.mark("LIVE_SETTINGS_CACHED");
            Log.i(TAG, "Using cached linkage settings for " + source);
            String cachedProfiles = cached.getString("profiles");
            if (cachedProfiles != null && DYNAMIC_PROFILES.isEmpty()) {
                applyDynamicProfiles(cachedProfiles);
            }
        }
        return cached;
    }

    private static Bundle perSource(Bundle config, String source) {
        Bundle out = new Bundle();
        out.putBoolean("liveEnabled", config.getBoolean("liveEnabled", false));
        out.putBoolean("syncAllFocus", config.getBoolean("syncAllFocus", false));
        out.putBoolean("syncMedia", config.getBoolean("syncMedia", false));
        out.putBoolean("syncCall", config.getBoolean("syncCall", false));
        out.putBoolean("probe", config.getBoolean("probe", false));
        out.putInt("progressTemplate", config.getInt("progressTemplate", 1));
        java.util.List<String> packages = enabledList(config);
        java.util.List<String> disabled = disabledList(config);
        java.util.List<Integer> categories = config.getIntegerArrayList("categoryValues");
        int index = packages == null ? -1 : packages.indexOf(source);
        boolean explicitOff = disabled != null && disabled.contains(source);
        boolean syncAll = config.getBoolean("syncAllFocus", false);
        out.putBoolean("enabled", syncAll ? !explicitOff : index >= 0);
        out.putInt("categories",
                index >= 0 && categories != null && index < categories.size()
                        ? categories.get(index) : 0);
        return out;
    }

    private static java.util.List<String> enabledList(Bundle config) {
        if (config == null) return null;
        Object raw = config.get("enabledPackages");
        if (raw instanceof String[]) return java.util.Arrays.asList((String[]) raw);
        if (raw instanceof java.util.ArrayList) {
            java.util.ArrayList<String> list = new java.util.ArrayList<>();
            for (Object item : (java.util.ArrayList<?>) raw) {
                if (item instanceof String) list.add((String) item);
            }
            return list;
        }
        return null;
    }

    private static java.util.List<String> disabledList(Bundle config) {
        if (config == null) return null;
        Object raw = config.get("disabledPackages");
        if (raw instanceof String[]) return java.util.Arrays.asList((String[]) raw);
        if (raw instanceof java.util.ArrayList) {
            java.util.ArrayList<String> list = new java.util.ArrayList<>();
            for (Object item : (java.util.ArrayList<?>) raw) {
                if (item instanceof String) list.add((String) item);
            }
            return list;
        }
        return null;
    }

    private static void cacheSettings(Context host, String source, Bundle settings) {
        try {
            java.util.List<String> enabled = enabledList(settings);
            java.util.List<String> disabled = disabledList(settings);
            host.getSharedPreferences("linkage_cache", Context.MODE_PRIVATE).edit()
                    .putBoolean("liveEnabled", settings.getBoolean("liveEnabled", false))
                    .putBoolean("syncAllFocus", settings.getBoolean("syncAllFocus", false))
                    .putBoolean("syncMedia", settings.getBoolean("syncMedia", false))
                    .putBoolean("syncCall", settings.getBoolean("syncCall", false))
                    .putBoolean("probe", settings.getBoolean("probe", false))
                    .putInt("progressTemplate", settings.getInt("progressTemplate", 1))
                    .putInt("categories", settings.getInt("categories", 0))
                    .putString("enabledPackages",
                            enabled == null ? "" : android.text.TextUtils.join(",", enabled))
                    .putString("disabledPackages",
                            disabled == null ? "" : android.text.TextUtils.join(",", disabled))
                    .putBoolean("enabled." + source, settings.getBoolean("enabled", false))
                    .putString("profiles", settings.getString("profiles"))
                    .putLong("savedAt", System.currentTimeMillis())
                    .apply();
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not persist linkage settings cache", error);
        }
    }

    private Bundle cachedSettings(Context host, String source) {
        try {
            android.content.SharedPreferences prefs =
                    host.getSharedPreferences("linkage_cache", Context.MODE_PRIVATE);
            if (!prefs.contains("savedAt")) return null;
            Bundle settings = new Bundle();
            settings.putBoolean("liveEnabled", prefs.getBoolean("liveEnabled", false));
            settings.putBoolean("syncAllFocus", prefs.getBoolean("syncAllFocus", false));
            settings.putBoolean("syncMedia", prefs.getBoolean("syncMedia", false));
            settings.putBoolean("syncCall", prefs.getBoolean("syncCall", false));
            settings.putBoolean("probe", prefs.getBoolean("probe", false));
            settings.putInt("progressTemplate", prefs.getInt("progressTemplate", 1));
            settings.putInt("categories", prefs.getInt("categories", 0));
            String cachedProfiles = prefs.getString("profiles", null);
            if (cachedProfiles != null && !cachedProfiles.isEmpty()) {
                settings.putString("profiles", cachedProfiles);
            }
            String enabledCsv = prefs.getString("enabledPackages", null);
            String disabledCsv = prefs.getString("disabledPackages", "");
            if (enabledCsv != null) {
                java.util.List<String> enabled =
                        enabledCsv.isEmpty() ? new java.util.ArrayList<>()
                                : java.util.Arrays.asList(enabledCsv.split(","));
                java.util.List<String> disabled = disabledCsv.isEmpty()
                        ? new java.util.ArrayList<>() : java.util.Arrays.asList(disabledCsv.split(","));
                boolean syncAll = settings.getBoolean("syncAllFocus", false);
                settings.putBoolean("enabled",
                        syncAll ? !disabled.contains(source) : enabled.contains(source));
            } else {
                settings.putBoolean("enabled", prefs.getBoolean("enabled." + source, false));
            }
            return settings;
        } catch (RuntimeException error) {
            return null;
        }
    }

    private void scheduleTimerUpdate(Context host, ActiveEntry entry, long remaining) {
        entry.timerUpdate = () -> {
            if (active.get(entry.key) != entry) return;
            try {
                if (host instanceof NotificationListenerService
                        && DndSyncBridge.shouldSuppressForPhoneDnd((NotificationListenerService) host, entry.source)) {
                    finish(entry);
                } else {
                    post(host, entry.source);
                }
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "Could not refresh Xiaomi countdown", error);
            }
        };
        long delay = remaining > ENDING_SOON_MS ? remaining - ENDING_SOON_MS : remaining;
        timerUpdates.postDelayed(entry.timerUpdate, delay);
    }

    private void cancelTimerUpdate(ActiveEntry entry) {
        if (entry.timerUpdate != null) {
            timerUpdates.removeCallbacks(entry.timerUpdate);
            entry.timerUpdate = null;
        }
    }

    void finishAll() {
        for (ActiveEntry entry : new java.util.ArrayList<>(active.values())) {
            try {
                finish(entry);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "Could not finish Xiaomi live window", error);
            }
        }
    }

    boolean remove(StatusBarNotification notification) throws ReflectiveOperationException {
        ActiveEntry entry = active.get(cardKey(notification));
        if (entry == null) return false;
        if (isFluid(notification)) {
            schedulePendingFinish(entry);
            return true;
        }
        finish(entry);
        return true;
    }

    private void schedulePendingFinish(ActiveEntry entry) {
        cancelPendingFinish(entry);
        entry.pendingFinish = () -> {
            if (active.get(entry.key) != entry) return;
            try {
                finish(entry);
            } catch (ReflectiveOperationException | RuntimeException error) {
                Log.w(TAG, "Could not finish fluid card", error);
            }
        };
        timerUpdates.postDelayed(entry.pendingFinish, FLUID_GRACE_MS);
    }

    private void cancelPendingFinish(ActiveEntry entry) {
        if (entry.pendingFinish != null) {
            timerUpdates.removeCallbacks(entry.pendingFinish);
            entry.pendingFinish = null;
        }
    }

    private void finish(ActiveEntry entry) throws ReflectiveOperationException {
        cancelTimerUpdate(entry);
        cancelPendingFinish(entry);
        active.remove(entry.key);
        java.util.Iterator<Map.Entry<String, String>> it = fluidKeys.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().equals(entry.key)) it.remove();
        }
        send(entry.source, entry.event, "", "", "", "", -1, 2);
    }

    private void evictIfFull() throws ReflectiveOperationException {
        if (active.size() >= MAX_ACTIVE) {
            finish(active.values().iterator().next());
        }
    }

    private void send(
            StatusBarNotification source,
            String event,
            String title,
            String body,
            String capsuleTitle,
            String capsuleBody,
            int progress,
            int phase
    ) throws ReflectiveOperationException {
        StatusBarNotification packet = source.clone();
        Bundle extras = new Bundle();
        String displayBody = withProgress(body, progress, 120);
        boolean hasProgress = progress >= 0 && progress <= 100;
        int liveType = hasProgress ? 3 : progressTemplate();
        extras.putCharSequence(Notification.EXTRA_TITLE, title);
        extras.putCharSequence(Notification.EXTRA_TEXT, displayBody);
        extras.putString("notification.live.titleOverlay", title);
        extras.putString("notification.live.contentOverlay", displayBody);
        extras.putInt("notification.live.operation", phase);
        extras.putInt("notification.live.type", liveType);
        extras.putString("notification.live.event", event);

        Bundle capsule = new Bundle();
        capsule.putInt("notification.live.capsuleStatus", 1);
        capsule.putInt("notification.live.capsuleType", 1);
        capsule.putString("notification.live.capsuleTitle", clip(capsuleTitle, 24));
        capsule.putString("notification.live.capsuleContent", withProgress(capsuleBody, progress, 40));
        extras.putBundle("notification.live.capsule", capsule);

        if (hasProgress) {
            Bundle feature = new Bundle();
            feature.putInt("notification.live.feature.progressType", 1);
            feature.putInt("notification.live.feature.progress", progress);
            feature.putInt("notification.live.feature.progressColor", 0xFF3D7EFF);
            feature.putInt("notification.live.feature.progressBgColor", 0x333D7EFF);
            feature.putString("notification.live.feature.titleText", clip(title, 24));
            feature.putString("notification.live.feature.contentText", clip(displayBody, 60));
            extras.putBundle("notification.live.feature", feature);
        }

        extras.putLong("notification.live.keepTime", 60_000L);

        packet.getNotification().extras = extras;
        try {
            forward.invoke(handler, packet);
        } catch (ReflectiveOperationException | RuntimeException error) {
            LinkageDiagnostics.failure("LIVE_SUBMIT_FAILED", error);
            throw error;
        }
        LinkageDiagnostics.mark(phase == 0 ? "LIVE_CREATED" : phase == 1 ? "LIVE_UPDATED" : "LIVE_ENDED");
        if ("NAVIGATION".equals(event)) LinkageDiagnostics.mark("LIVE_NAVIGATION_SENT");
        Log.i(TAG, "Converted live lifecycle phase=" + phase
                + " event=" + event
                + " progress=" + progress
                + " title=" + title);
    }

    private static String cardKey(StatusBarNotification notification) {
        if (notification == null) return "";
        String serviceId = fluidServiceId(notification);
        if (serviceId != null) {
            return "fluid:" + notification.getPackageName() + ":" + serviceId;
        }
        return notification.getKey();
    }

    private static boolean isFluid(StatusBarNotification notification) {
        return notification != null
                && notification.getNotification() != null
                && (hasColorosFluidMarker(notification.getNotification().extras)
                    || taggedServiceId(notification) != null);
    }

    private static boolean hasColorosFluidMarker(Bundle extras) {
        if (extras == null) return false;
        try {
            if (extras.containsKey("op_fluid_serviceId")) return true;
            for (String key : extras.keySet()) {
                if (key != null && key.startsWith("op_fluid")) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    private static int estimateStepProgress(String raw) {
        if (raw == null || raw.isEmpty()) return -1;
        boolean hasStep1 = raw.contains("接单");
        boolean hasStep2 = raw.contains("取货") || raw.contains("出餐") || raw.contains("出库");
        boolean hasStep3 = raw.contains("送达") || raw.contains("收货");
        if (!hasStep1 || !hasStep2 || !hasStep3) return -1;
        if (raw.contains("已送达") || raw.contains("已收货") || raw.contains("确认收货")) return 100;
        if (raw.contains("正在送货") || raw.contains("配送中") || raw.contains("派送中")
                || raw.contains("正在派送") || raw.contains("骑手")) return 65;
        if (raw.contains("已取") || raw.contains("已出餐") || raw.contains("已出库")
                || raw.contains("已取货") || raw.contains("拣货完成")) return 45;
        if (raw.contains("待取") || raw.contains("待配送") || raw.contains("备货中")
                || raw.contains("商家正在备货") || raw.contains("骑手正在取货")) return 25;
        if (raw.contains("已接单") || raw.contains("商家已接单") || raw.contains("等待商家")) return 10;
        return 30;
    }

    private static String withProgress(String text, int progress, int limit) {
        if (progress < 0 || progress > 100) return clip(text, limit);
        String percent = progress + "%";
        String visibleText = clip(text, limit);
        if (visibleText.contains(percent)) return visibleText;
        return clip(text.isEmpty() ? percent : percent + " · " + text, limit);
    }

    private int progressTemplate() {
        Bundle config = pushed;
        if (config != null) return config.getInt("progressTemplate", 1) == 3 ? 3 : 1;
        Context context = hostContext;
        if (context == null) return 1;
        try {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences("linkage_cache", Context.MODE_PRIVATE);
            return prefs.getInt("progressTemplate", 1) == 3 ? 3 : 1;
        } catch (RuntimeException error) {
            return 1;
        }
    }

    private static JSONObject parseFocusModel(String payload) {
        if (payload == null || payload.isEmpty() || payload.length() > 65_536) return new JSONObject();
        try {
            JSONObject document = new JSONObject(payload);
            Object nested = document.opt("param_v2");
            JSONObject model = nested instanceof JSONObject ? (JSONObject) nested
                    : nested instanceof String ? new JSONObject((String) nested) : document;
            for (String key : new String[]{"param_island", "business", "ticker", "aodTitle", "scene", "timerWhen", "timerType"}) {
                if (!model.has(key) && document.has(key)) model.put(key, document.get(key));
            }
            return model;
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    private static long timerRemaining(JSONObject model) {
        JSONObject highlight = model.optJSONObject("highlightInfo");
        JSONObject timer = highlight == null ? null : highlight.optJSONObject("timerInfo");
        if (timer == null && !"timer".equals(model.optString("scene"))) return -1;
        JSONObject timing = timer == null ? model : timer;
        if (timing.optInt("timerType") != -1) return -1;
        long end = timing.optLong("timerWhen");
        if (end <= 0) return -1;
        long remaining = end - System.currentTimeMillis();
        return remaining > MAX_TIMER_MS ? -1 : Math.max(0, remaining);
    }

    private static String timerText(long remaining) {
        long seconds = (remaining + 999) / 1000;
        long hours = seconds / 3600;
        return hours > 0
                ? String.format(Locale.ROOT, "剩余 %d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "剩余 %02d:%02d", seconds / 60, seconds % 60);
    }

    private static String timerSemanticText(ActiveEntry entry) {
        if (entry.countingUp) {
            return entry.countStart > 0 ? clockText(entry.countStart) + " 起" : "计时中";
        }
        long endAt = entry.fluidEndAt;
        if (endAt <= 0) {
            return entry.lastClockMs > 0 ? timerText(entry.lastClockMs) : "";
        }
        return endAtText(endAt);
    }

    private static String endAtText(long endAtMillis) {
        long left = endAtMillis - System.currentTimeMillis();
        if (left <= 0) return "已结束";
        if (left <= ENDING_SOON_MS) return "即将结束";
        return "预计 " + clockText(endAtMillis) + " 结束";
    }

    private static String clockText(long millis) {
        Date target = new Date(millis);
        String hhmm = new SimpleDateFormat("HH:mm", Locale.ROOT).format(target);
        java.util.Calendar today = java.util.Calendar.getInstance();
        java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTime(target);
        boolean sameDay = today.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR)
                && today.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR);
        if (sameDay) return hhmm;
        today.add(java.util.Calendar.DAY_OF_YEAR, 1);
        boolean tomorrow = today.get(java.util.Calendar.YEAR) == then.get(java.util.Calendar.YEAR)
                && today.get(java.util.Calendar.DAY_OF_YEAR) == then.get(java.util.Calendar.DAY_OF_YEAR);
        return tomorrow ? "明天 " + hhmm : new SimpleDateFormat("M月d日 HH:mm", Locale.ROOT).format(target);
    }

    private static final class ParsedContent {
        final String title;
        final String body;
        final String capsuleTitle;
        final String capsuleBody;
        final int progress;

        ParsedContent(String title, String body, String capsuleTitle, String capsuleBody, int progress) {
            this.title = title;
            this.body = body;
            this.capsuleTitle = capsuleTitle;
            this.capsuleBody = capsuleBody;
            this.progress = progress;
        }
    }

    private static ParsedContent extractContent(Context host, String source, Bundle original, JSONObject model) {
        String title = "";
        String body = "";
        String capsuleTitle = "";
        String capsuleBody = "";

        JSONObject baseInfo = model.optJSONObject("baseInfo");
        if (baseInfo != null) {
            title = firstNonEmpty(title, baseInfo.optString("title"), baseInfo.optString("extraTitle"));
            body = firstNonEmpty(body, baseInfo.optString("content"), baseInfo.optString("subContent"), baseInfo.optString("subTitle"));
        }

        JSONObject highlightV3 = model.optJSONObject("highlightInfoV3");
        if (highlightV3 != null) {
            title = firstNonEmpty(title, highlightV3.optString("primaryText"));
            body = firstNonEmpty(body, highlightV3.optString("secondaryText"));
        }

        JSONObject highlight = model.optJSONObject("highlightInfo");
        if (highlight != null) {
            title = firstNonEmpty(title, highlight.optString("title"));
            body = firstNonEmpty(body, highlight.optString("content"), highlight.optString("subContent"));
        }

        JSONObject chatInfo = model.optJSONObject("chatInfo");
        if (chatInfo != null) {
            title = firstNonEmpty(title, chatInfo.optString("title"));
            body = firstNonEmpty(body, chatInfo.optString("content"));
        }

        JSONObject hintInfo = model.optJSONObject("hintInfo");
        if (hintInfo != null) {
            title = firstNonEmpty(title, hintInfo.optString("title"));
            body = firstNonEmpty(body, hintInfo.optString("content"));
        }

        JSONObject island = model.optJSONObject("param_island");
        if (island != null) {
            JSONObject big = island.optJSONObject("bigIslandArea");
            if (big != null) {
                JSONObject left = big.optJSONObject("imageTextInfoLeft");
                if (left != null) {
                    JSONObject textInfo = left.optJSONObject("textInfo");
                    if (textInfo != null) {
                        capsuleTitle = firstNonEmpty(capsuleTitle, textInfo.optString("title"));
                        capsuleBody = firstNonEmpty(capsuleBody, textInfo.optString("content"));
                    }
                }
                JSONObject right = big.optJSONObject("imageTextInfoRight");
                if (right != null) {
                    JSONObject textInfo = right.optJSONObject("textInfo");
                    if (textInfo != null) {
                        capsuleBody = firstNonEmpty(capsuleBody, textInfo.optString("title"), textInfo.optString("content"));
                    }
                }
                JSONObject digit = big.optJSONObject("fixedWidthDigitInfo");
                if (digit != null) {
                    String d = clean(digit.optString("digit"));
                    String c = clean(digit.optString("content"));
                    if (!d.isEmpty()) {
                        capsuleTitle = firstNonEmpty(capsuleTitle, c.isEmpty() ? d : (d + " " + c));
                    }
                }
            }
        }

        String stdTitle = clean(original.getCharSequence(Notification.EXTRA_TITLE));
        String stdText = clean(original.getCharSequence(Notification.EXTRA_TEXT));
        String stdBig = clean(original.getCharSequence(Notification.EXTRA_BIG_TEXT));
        String stdSub = clean(original.getCharSequence(Notification.EXTRA_SUB_TEXT));
        String ticker = clean(model.optString("ticker"));
        String aodTitle = clean(model.optString("aodTitle"));

        title = firstNonEmpty(title, stdTitle, aodTitle, appLabel(host, source));
        body = firstNonEmpty(body, stdText, stdBig, stdSub, ticker, capsuleBody);
        capsuleTitle = firstNonEmpty(capsuleTitle, ticker, title);
        capsuleBody = firstNonEmpty(capsuleBody, body);

        int progress = extractProgress(original, model);
        return new ParsedContent(title, body, capsuleTitle, capsuleBody, progress);
    }

    private static boolean isTaobaoTakeout(String source, JSONObject model) {
        return ("com.taobao.taobao".equals(source) || "me.ele".equals(source))
                && "foodDelivery".equalsIgnoreCase(model.optString("scene"));
    }

    private static int extractProgress(Bundle original, JSONObject model) {
        JSONObject progressInfo = model.optJSONObject("progressInfo");
        if (progressInfo != null && progressInfo.has("progress")) {
            int p = progressInfo.optInt("progress", -1);
            if (p >= 0 && p <= 100) return p;
        }
        JSONObject multiProgress = model.optJSONObject("multiProgressInfo");
        if (multiProgress != null && multiProgress.has("progress")) {
            int p = multiProgress.optInt("progress", -1);
            if (p >= 0 && p <= 100) return p;
        }
        int max = original.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        int cur = original.getInt(Notification.EXTRA_PROGRESS, -1);
        boolean indet = original.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        if (!indet && max > 0 && cur >= 0) {
            return Math.max(0, Math.min(100, (int) Math.round((cur * 100.0) / max)));
        }
        return -1;
    }

    private static String classify(
            String source,
            String business,
            String title,
            String body,
            boolean media,
            boolean call
    ) {
        String value = business == null ? "" : business.toLowerCase(Locale.ROOT);
        String content = title + " " + body;

        // 手表实况窗只有四种图标（DELIVERY/TAXI/PICK_UP/QUEUE，其它被丢弃）。
        // 媒体播放落 QUEUE（进度/时间语义），不再默认骑手。
        if (media || SourceSettings.isKnownMedia(source)) return "QUEUE";
        if ("com.sdu.didi.psnger".equals(source)
                || "com.t3go.passenger".equals(source)
                || "cn.caocaokeji.user".equals(source)
                || "com.jingyao.easybike".equals(source)
                || value.contains("taxi") || value.contains("ride") || value.contains("car")) {
            return "TAXI";
        }
        if ("com.sankuai.meituan.takeoutnew".equals(source)
                || "com.sankuai.meituan".equals(source)
                || "me.ele".equals(source)
                || "com.cainiao.wireless".equals(source)
                || "com.sf.activity".equals(source)
                || value.contains("delivery") || value.contains("takeout")
                || value.contains("food") || value.contains("express") || value.contains("logistics")) {
            return "DELIVERY";
        }
        if ("com.MobileTicket".equals(source)
                || value.contains("train") || value.contains("rail")
                || content.contains("检票口") || content.contains("车次") || content.contains("高铁")) {
            return "TRAIN";
        }
        if ("com.umetrip.android.msky.app".equals(source)
                || "com.feeyo.vz.pro.app".equals(source)
                || value.contains("flight") || value.contains("plane")
                || content.contains("登机口") || content.contains("航班")) {
            return "FLIGHT";
        }
        if ("com.autonavi.minimap".equals(source)
                || "com.baidu.BaiduMap".equals(source)
                || "com.tencent.map".equals(source)
                || value.contains("navi") || value.contains("map")) {
            return "TAXI";
        }
        if (value.contains("queue") || content.contains("排队") || content.contains("取餐") || content.contains("制作中")) {
            return "QUEUE";
        }
        if (value.contains("timer") || value.contains("countdown")
                || content.contains("倒计时") || content.contains("计时")) {
            return "QUEUE";
        }
        if (value.contains("score") || value.contains("sport")) {
            return "SCORE";
        }
        if (value.contains("rent") || content.contains("充电宝")) {
            return "RENT";
        }
        if (content.contains("配送") || content.contains("闪购") || content.contains("外卖") || content.contains("骑手") || content.contains("快递")) {
            return "DELIVERY";
        }
        if (content.contains("打车") || content.contains("司机") || content.contains("上车点") || content.contains("网约车")) {
            return "TAXI";
        }
        return "DELIVERY";
    }

    private static final class FluidText {
        private static final String[] TITLE_KEYS = {
                "maintitle", "primarytext", "contenttitle", "cardtitle", "bigtitle", "name"};
        private static final String[] BODY_KEYS = {
                "content", "text", "subtitle", "subcontent", "secondarytext", "desc",
                "description", "summary", "maintext", "extratext", "contenttext", "subtext"};
        private static final String[] END_KEYS = {
                "endtime", "expiretime", "endtimestamp", "timerendtime", "countdownendtime",
                "deadline", "finishtime", "targettime", "timerwhen", "enddate"};

        final String title;
        final String body;
        final String entity;
        final long endAt;
        final int progress;

        private FluidText(String title, String body, String entity, long endAt, int progress) {
            this.title = title;
            this.body = body;
            this.entity = entity;
            this.endAt = endAt;
            this.progress = progress;
        }

        static FluidText parse(JSONObject card) {
            Collector collector = new Collector();
            for (String field : new String[]{"widget", "extra", "data", "desc"}) {
                String raw = card.optString(field, "");
                if (raw.isEmpty()) continue;
                String trimmed = raw.trim();
                if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
                    try {
                        collector.walk(new org.json.JSONTokener(trimmed).nextValue());
                        continue;
                    } catch (Exception ignored) {
                    }
                }
                collector.lines(trimmed);
            }

            String title = "";
            String body = "";
            int progress = -1;
            JSONObject primary = collector.primary;
            if (primary != null) {
                title = clean(primaryTitle(primary));
                body = clean(primary.optString("content", ""));
                if (body.isEmpty()) body = clean(primary.optString("subContent", ""));
            }
            if (title.isEmpty()) title = clean(collector.first(TITLE_KEYS));
            if (body.isEmpty()) body = clean(collector.first(BODY_KEYS));
            if (body.isEmpty() && collector.capsule != null) {
                body = clean(collector.capsule.optString("rightText",
                        collector.capsule.optString("legacyText", "")));
            }
            if (collector.secondary != null) {
                String type = collector.secondary.optString("type", "");
                int value = collector.secondary.optInt("progress", -1);
                if (value >= 0 && value <= 100
                        && (type.isEmpty() || "PROGRESS".equalsIgnoreCase(type))) {
                    progress = value;
                }
            }
            if (progress < 0) progress = collector.progress();
            if (title.isEmpty() && body.isEmpty()) return null;
            if (title.isEmpty()) title = body;
            if (body.equals(title)) body = "";
            return new FluidText(title, body,
                    collector.first(new String[]{"entityname"}),
                    collector.time(END_KEYS), progress);
        }

        private static String primaryTitle(JSONObject primary) {
            Object raw = primary.opt("title");
            if (raw instanceof org.json.JSONArray) {
                org.json.JSONArray array = (org.json.JSONArray) raw;
                for (int i = 0; i < array.length(); i++) {
                    Object item = array.opt(i);
                    if (item instanceof JSONObject) {
                        String text = ((JSONObject) item).optString("text", "");
                        if (!text.isEmpty()) return text;
                    } else if (item != null) {
                        String text = String.valueOf(item);
                        if (!text.isEmpty()) return text;
                    }
                }
            } else if (raw != null) {
                return String.valueOf(raw);
            }
            return "";
        }

        private static final class Collector {
            private final Map<String, Object> values = new LinkedHashMap<>();
            JSONObject primary;
            JSONObject capsule;
            JSONObject secondary;

            void put(String key, Object value) {
                if (key == null || value == null) return;
                values.putIfAbsent(key.toLowerCase(Locale.ROOT), value);
            }

            void walk(Object node) {
                if (node instanceof JSONObject) {
                    JSONObject object = (JSONObject) node;
                    java.util.Iterator<String> keys = object.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        Object value = object.opt(key);
                        if (value instanceof String || value instanceof Number || value instanceof Boolean) {
                            put(key, value);
                        } else if (value instanceof JSONObject) {
                            note(key, (JSONObject) value);
                            walk(value);
                        } else if (value != null) {
                            walk(value);
                        }
                    }
                } else if (node instanceof org.json.JSONArray) {
                    org.json.JSONArray array = (org.json.JSONArray) node;
                    for (int i = 0; i < array.length(); i++) walk(array.opt(i));
                }
            }

            private void note(String key, JSONObject value) {
                switch (key.toLowerCase(Locale.ROOT)) {
                    case "primary":
                        if (primary == null) primary = value;
                        break;
                    case "capsule":
                        if (capsule == null) capsule = value;
                        break;
                    case "secondarydata":
                        if (secondary == null) secondary = value;
                        break;
                    default:
                        break;
                }
            }

            void lines(String text) {
                for (String line : text.split("\n")) {
                    int eq = line.indexOf('=');
                    if (eq <= 0) continue;
                    put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
                }
            }

            String first(String[] keys) {
                for (String key : keys) {
                    Object value = values.get(key);
                    if (value == null) continue;
                    String text = String.valueOf(value).trim();
                    if (!text.isEmpty() && !"null".equalsIgnoreCase(text)) return text;
                }
                return "";
            }

            long time(String[] keys) {
                for (String key : keys) {
                    Object value = values.get(key);
                    if (value == null) continue;
                    long raw;
                    try {
                        raw = Long.parseLong(String.valueOf(value).trim());
                    } catch (NumberFormatException ignored) {
                        continue;
                    }
                    if (raw > 1_000_000_000_000L) return raw;
                    if (raw > 1_000_000_000L) return raw * 1000L;
                }
                return 0L;
            }

            int progress() {
                String text = first(new String[]{"progress", "percent", "percentage"});
                if (text.isEmpty()) return -1;
                try {
                    double value = Double.parseDouble(text.replace("%", "").trim());
                    if (value > 0 && value <= 1) value *= 100;
                    int percent = (int) Math.round(value);
                    return percent >= 0 && percent <= 100 ? percent : -1;
                } catch (NumberFormatException ignored) {
                    return -1;
                }
            }
        }
    }

    private static String eventForEntity(String entity) {
        if (entity == null || entity.isEmpty()) return null;
        switch (entity.toUpperCase(Locale.ROOT)) {
            case "TAXI":
                return "TAXI";
            case "DELIVERY":
                return "DELIVERY";
            case "PICKUP":
                return "PICK_UP";
            case "NAVIGATION":
                return "NAVIGATION";
            case "MATCH":
                return "SCORE";
            case "TASK":
                return "DELIVERY";
            default:
                return null;
        }
    }

    private static String firstNonEmpty(String... candidates) {        for (String c : candidates) {
            String cleaned = clean(c);
            if (!cleaned.isEmpty()) return cleaned;
        }
        return "";
    }

    private static String appLabel(Context context, String source) {
        PackageManager pm = context.getPackageManager();
        try {
            return clean(pm.getApplicationLabel(pm.getApplicationInfo(source, 0)));
        } catch (PackageManager.NameNotFoundException ignored) {
            return source;
        }
    }

    private static String clean(CharSequence text) {
        if (text == null) return "";
        String raw = text.toString();
        if (INLINE_FORMAT.matcher(raw).find()) {
            raw = Html.fromHtml(raw, Html.FROM_HTML_MODE_COMPACT).toString();
        }
        String plain = raw.replace('\n', ' ').replace('\r', ' ').replace('\ufffc', ' ').trim();
        if (plain.isEmpty() || "null".equalsIgnoreCase(plain)) return "";
        return clip(plain, 120);
    }

    private static String clip(String text, int maxLen) {
        if (text == null) return "";
        if (text.length() <= maxLen) return text;
        int end = Character.isHighSurrogate(text.charAt(maxLen - 1)) ? maxLen - 1 : maxLen;
        return text.substring(0, end);
    }
}
