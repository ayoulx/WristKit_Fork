package dev.wristkit;

import android.util.Log;
import android.webkit.WebView;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

final class WeightPageTrim {
    private static final String ACTIVITY = "com.huawei.health.h5pro.core.H5ProWebViewActivity";
    private static final String INSTANCE = "com.huawei.health.h5pro.vengine.H5ProInstance";
    private static final String PACKAGE = "com.huawei.health.h5.weight";

    private static final String SCRIPT = "(function(){"
            + "if(document.getElementById('codex-weight-trim-css'))return 'already';"
            + "if(!document.head||!CSS.supports('selector(:has(*))'))return 'unavailable';"
            + "var style=document.createElement('style');style.id='codex-weight-trim-css';"
            + "var scope='#home-wrap #day-tab ',marker='#custom-recipes-big-card-wrap';"
            + "style.textContent=scope+marker+','+scope+marker+' ~ *,'"
            + "+scope+':has('+marker+') ~ *{display:none!important}';"
            + "document.head.appendChild(style);return 'installed';"
            + "})();";

    static void install(XposedInterface framework, ClassLoader loader, DetailSettings settings) {
        try {
            Class<?> activity = Class.forName(ACTIVITY, false, loader);
            Class<?> instance = Class.forName(INSTANCE, false, loader);
            Method getWebView = instance.getMethod("getWebView");
            Method getAppInfo = instance.getMethod("getAppInfo");
            Method getPkgName = getAppInfo.getReturnType().getMethod("getPkgName");

            Method loaded = activity.getDeclaredMethod("onNewPageLoaded", instance, String.class);
            framework.hook(loaded).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object page = chain.getArg(0);
                        if (settings.hides(DetailSettings.Rule.WEIGHT_TAIL)
                                && isWeight(page, getAppInfo, getPkgName)) {
                            WebView web = (WebView) getWebView.invoke(page);
                            if (web != null) {
                                web.evaluateJavascript(SCRIPT, result -> {
                                    if ("\"installed\"".equals(result)) {
                                        Log.i(DetailTrimModule.TAG, "Applied WEIGHT_TAIL");
                                    }
                                });
                            }
                        }
                        return chain.proceed();
                    });
        } catch (ReflectiveOperationException e) {
            Log.w(DetailTrimModule.TAG, "Weight page hook unavailable", e);
        }
    }

    private static boolean isWeight(Object page, Method getAppInfo, Method getPkgName)
            throws ReflectiveOperationException {
        if (page == null) return false;
        Object info = getAppInfo.invoke(page);
        return info != null && PACKAGE.equals(getPkgName.invoke(info));
    }

    private WeightPageTrim() {}
}
