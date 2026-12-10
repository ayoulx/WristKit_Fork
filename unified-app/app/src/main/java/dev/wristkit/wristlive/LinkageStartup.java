package dev.wristkit.wristlive;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public final class LinkageStartup extends Application {
    @Override public void onCreate() {
        super.onCreate();
        grantBridgeAccess(this);
    }

    public static void grantBridgeAccess(Context context) {
        for (String target : new String[]{"com.huawei.health", "com.miui.notification"}) {
            try {
                // 根 URI 的读写授权既覆盖 /visibility，也是宿主解析 Provider 的可见性凭证。
                context.grantUriPermission(target, SourceSettings.URI,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                context.grantUriPermission(target, SourceSettings.URI.buildUpon().appendPath("visibility").build(),
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (RuntimeException error) {
                Log.w("FitLinkage", "Could not grant bridge access to " + target, error);
            }
        }
    }

    public static final class RestoreAccess extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            grantBridgeAccess(context);
        }
    }
}
