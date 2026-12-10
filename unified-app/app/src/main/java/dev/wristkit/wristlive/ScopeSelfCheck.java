package dev.wristkit.wristlive;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 模块挂载自证（无 Root）。
 *
 * <p>每个被 hook 的进程注册一个应答器；模块界面向目标包发有序广播，
 * 收到应答即证明「该包已勾选作用域且本模块确实挂载」。取代 root 读
 * LSPosed 配置库的旧方案——检测本身不再依赖 Root。</p>
 */
public final class ScopeSelfCheck {
    public static final String ACTION = "dev.wristkit.SCOPE_PING";
    private static final String TAG = "FitScopeCheck";

    private ScopeSelfCheck() {}

    /** 在被 hook 的进程里注册应答器。Application 未就绪时指数退避重试。 */
    public static void install(String pkg) {
        install(pkg, 0);
    }

    private static void install(String pkg, int attempt) {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Object app = activityThread.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                Context context = ((Context) app).getApplicationContext();
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context receiverContext, Intent intent) {
                        if (intent == null || !isOrderedBroadcast()) return;
                        Bundle data = new Bundle();
                        data.putString("pkg", context.getPackageName());
                        data.putString("process", String.valueOf(android.os.Process.myPid()));
                        setResultExtras(data);
                    }
                };
                context.registerReceiver(receiver, new IntentFilter(ACTION),
                        Context.RECEIVER_EXPORTED);
                Log.i(TAG, "Scope ping ready in " + pkg);
                return;
            }
        } catch (Throwable error) {
            Log.w(TAG, "Scope ping install failed for " + pkg + " attempt " + attempt, error);
        }
        if (attempt < 8) {
            long delay = Math.min(300L << attempt, 8_000L);
            Handler handler = new Handler(Looper.getMainLooper());
            handler.postDelayed(() -> install(pkg, attempt + 1), delay);
        }
    }

    /**
     * 向目标包发挂载自证查询。收到应答回调 true；超时（1.5 秒）回调 false。
     * 同步阻塞版，供后台线程使用。
     */
    public static boolean queryBlocking(Context context, String pkg) {
        if (context == null || pkg == null) return false;
        CountDownLatch latch = new CountDownLatch(1);
        Map<String, Boolean> hit = new ConcurrentHashMap<>();
        Handler main = new Handler(Looper.getMainLooper());
        Intent request = new Intent(ACTION).setPackage(pkg);
        try {
            context.sendOrderedBroadcast(request, null, (String) null,
                    new BroadcastReceiver() {
                        @Override public void onReceive(Context receiverContext, Intent response) {
                            Bundle data = getResultExtras(false);
                            hit.put("ok", data != null && pkg.equals(data.getString("pkg")));
                            latch.countDown();
                        }
                    }, main, 0, null, null);
        } catch (RuntimeException error) {
            Log.w(TAG, "Scope ping send failed for " + pkg, error);
            return false;
        }
        try {
            // 发送方没有应答器命中时有序广播也会立即回调，这里主要防 ROM 丢广播。
            return latch.await(1_500, TimeUnit.MILLISECONDS) && Boolean.TRUE.equals(hit.get("ok"));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 异步版。 */
    public static void query(Context context, String pkg, Consumer<Boolean> callback) {
        new Thread(() -> callback.accept(queryBlocking(context, pkg)), "scope-ping-" + pkg).start();
    }
}
