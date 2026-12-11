package dev.wristkit;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedInterface;

final class HomeCardFilter {
    private static final String HOME = "com.huawei.ui.homehealth.";
    private static final Map<String, String> CARD_SWITCHES = new HashMap<>();
    private static final Map<String, String> BOTTOM_TAB_LABELS = new HashMap<>();

    static {
        CARD_SWITCHES.put(HOME + "threecirclecard.ModelSetCardData", "hide.health.activity_rings");
        CARD_SWITCHES.put(HOME + "operationcard.OperationCardData", "hide.health.today_recommendation");
        CARD_SWITCHES.put(HOME + "healthtrend.HealthInsightsCardData", "hide.health.insights");
        CARD_SWITCHES.put(HOME + "healthheadlinecard.HealthHeadLinesCardData", "hide.health.headlines");
        CARD_SWITCHES.put(HOME + "operamsgcard.OperaMsgCardData", "hide.health.tips");
        CARD_SWITCHES.put(HOME + "quickentrycard.HealthQuickEntryCardData", "hide.health.quick_entries");

        BOTTOM_TAB_LABELS.put("今日", "hide.bottom.health");
        BOTTOM_TAB_LABELS.put("健康", "hide.bottom.health");
        BOTTOM_TAB_LABELS.put("运动", "hide.bottom.sport");
        BOTTOM_TAB_LABELS.put("会员", "hide.bottom.member");
        BOTTOM_TAB_LABELS.put("发现", "hide.bottom.member");
        BOTTOM_TAB_LABELS.put("设备", "hide.bottom.device");
        BOTTOM_TAB_LABELS.put("我的", "hide.bottom.mine");
    }

    private final TrimConfig config;
    private final DetailSettings detailSettings;
    private final long hostVersion;
    private int ringButtonsId;
    private int customCardRootId;
    private int modifyCardsBtnId;

    HomeCardFilter(TrimConfig config, DetailSettings detailSettings, long hostVersion) {
        this.config = config;
        this.detailSettings = detailSettings;
        this.hostVersion = hostVersion;
    }

    void install(XposedInterface framework, ClassLoader loader) {
        ringButtonsId = config.app().getResources().getIdentifier(
                "model_right_btn_area", "id", DetailTrimModule.HOST);
        customCardRootId = config.app().getResources().getIdentifier(
                "custom_card_root", "id", DetailTrimModule.HOST);
        modifyCardsBtnId = config.app().getResources().getIdentifier(
                "btn_modify_cards", "id", DetailTrimModule.HOST);
        try {
            Class<?> adapter = Class.forName(HOME + "adapter.HomeCardAdapter", false, loader);
            hookAdapterConstructorsAndRefresh(framework, adapter);
            hookAdapterBindForRingButtons(framework, adapter, loader);
            Log.i(DetailTrimModule.TAG, "Home card input filters ready");
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_HOME_CARDS", e);
            Log.w(DetailTrimModule.TAG, "Home card input unavailable", e);
        }
        installHomeFragmentRingGuard(framework, loader);
        installEditCards(framework, loader);
        installPromotion(framework, loader);
        installBottomTabsAndSearch(framework, loader);
    }

    private void hookAdapterConstructorsAndRefresh(XposedInterface framework, Class<?> adapter) {
        boolean ctorHooked = false;
        try {
            hookList(framework, adapter.getDeclaredConstructor(Context.class, List.class), 1);
            ctorHooked = true;
        } catch (NoSuchMethodException ignored) {
        }
        if (!ctorHooked) {
            for (Constructor<?> c : adapter.getDeclaredConstructors()) {
                Class<?>[] params = c.getParameterTypes();
                for (int i = 0; i < params.length; i++) {
                    if (List.class.isAssignableFrom(params[i])) {
                        hookList(framework, c, i);
                        break;
                    }
                }
            }
        }

        boolean refreshHooked = false;
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            try {
                hookList(framework, adapter.getDeclaredMethod("c", ArrayList.class), 0);
                refreshHooked = true;
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (!refreshHooked) {
            for (Method m : adapter.getDeclaredMethods()) {
                if (m.getParameterCount() == 1 && m.getReturnType() == void.class) {
                    Class<?> p0 = m.getParameterTypes()[0];
                    if (p0 == ArrayList.class || p0 == List.class) {
                        hookList(framework, m, 0);
                    }
                }
            }
        }
    }

    private void hookAdapterBindForRingButtons(XposedInterface framework, Class<?> adapter, ClassLoader loader) {
        try {
            Class<?> vh = Class.forName("androidx.recyclerview.widget.RecyclerView$ViewHolder", false, loader);
            Method bind = adapter.getMethod("onBindViewHolder", vh, int.class);
            Field itemViewField = vh.getField("itemView");
            framework.hook(bind).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (config.isEnabled()) {
                            Object holder = chain.getArg(0);
                            if (holder != null) {
                                Object v = itemViewField.get(holder);
                                if (v instanceof View) {
                                    View itemView = (View) v;
                                    if (ringButtonsId != 0) applyRingButtons(itemView);
                                    if (config.layout("hide.health.edit_cards")) {
                                        hideEditButtonInView(itemView);
                                    }
                                }
                            }
                        }
                        return res;
                    });
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void installHomeFragmentRingGuard(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> homeFrag = Class.forName(HOME + "HomeFragment", false, loader);
            Executable onCreateView = homeFrag.getDeclaredMethod(
                    "onCreateView", LayoutInflater.class, ViewGroup.class, Bundle.class);
            framework.hook(onCreateView).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (res instanceof View) {
                            View root = (View) res;
                            applyRingButtons(root);
                            root.post(() -> applyRingButtons(root));
                        }
                        return res;
                    });
            Executable onResume = homeFrag.getMethod("onResume");
            framework.hook(onResume).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (homeFrag.isInstance(chain.getThisObject())) {
                            try {
                                Object v = homeFrag.getMethod("getView").invoke(chain.getThisObject());
                                if (v instanceof View) applyRingButtons((View) v);
                            } catch (Throwable ignored) {
                            }
                        }
                        return res;
                    });
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void applyRingButtons(View root) {
        if (ringButtonsId == 0 || root == null) return;
        View area = root.findViewById(ringButtonsId);
        if (!(area instanceof ViewGroup)) return;
        ViewGroup group = (ViewGroup) area;
        boolean hide = config.isEnabled() && detailSettings.hides(DetailSettings.Rule.HOME_RING_BUTTONS);
        int targetVis = hide ? View.GONE : View.VISIBLE;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != targetVis) {
                child.setVisibility(targetVis);
                if (hide) LinkageDiagnostics.mark("TRIM_RULE_APPLIED_HOME_RING_BUTTONS");
            }
        }
        if (hide && group.getTag(0x7F0A9908) == null) {
            group.setTag(0x7F0A9908, Boolean.TRUE);
            group.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    if (config.isEnabled() && detailSettings.hides(DetailSettings.Rule.HOME_RING_BUTTONS)) {
                        child.setVisibility(View.GONE);
                    }
                }
                @Override
                public void onChildViewRemoved(View parent, View child) {}
            });
        }
    }

    private void installEditCards(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> holder = Class.forName(
                    HOME + "functionsetcard.FunctionSetCardViewHolder", false, loader);
            if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
                Field editField = holder.getDeclaredField("l");
                editField.setAccessible(true);
                for (String mName : new String[]{"h", "l"}) {
                    try {
                        Executable m = holder.getDeclaredMethod(mName);
                        framework.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                .intercept(chain -> {
                                    Object res = chain.proceed();
                                    if (config.layout("hide.health.edit_cards")) {
                                        Object v = editField.get(chain.getThisObject());
                                        if (v instanceof View && ((View) v).getVisibility() != View.GONE) {
                                            ((View) v).setVisibility(View.GONE);
                                        }
                                    }
                                    return res;
                                });
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                return;
            }
            Field itemViewField = holder.getField("itemView");
            for (Method m : holder.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType() == void.class) {
                    framework.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object res = chain.proceed();
                                if (config.layout("hide.health.edit_cards")) {
                                    Object iv = itemViewField.get(chain.getThisObject());
                                    if (iv instanceof View) hideEditButtonInView((View) iv);
                                }
                                return res;
                            });
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void hideEditButtonInView(View root) {
        if (modifyCardsBtnId != 0) {
            View btn = root.findViewById(modifyCardsBtnId);
            if (btn != null && btn.getVisibility() != View.GONE) {
                btn.setVisibility(View.GONE);
                LinkageDiagnostics.mark("TRIM_RULE_APPLIED_HOME_EDIT");
            }
        }
        if (customCardRootId != 0) {
            View custom = root.findViewById(customCardRootId);
            if (custom != null && custom.getVisibility() != View.GONE) custom.setVisibility(View.GONE);
        }
    }

    private void installBottomTabsAndSearch(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> nav = Class.forName(
                    "com.huawei.uikit.phone.hwbottomnavigationview.widget.HwBottomNavigationView",
                    false, loader);
            Executable onLayout = nav.getDeclaredMethod(
                    "onLayout", boolean.class, int.class, int.class, int.class, int.class);
            framework.hook(onLayout).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        ViewGroup view = (ViewGroup) chain.getThisObject();
                        applyBottomTabs(view);
                        Object result = chain.proceed();
                        redistributeBottomTabs(view);
                        return result;
                    });
            hookBottomBadgeMethod(framework, nav);
            Log.i(DetailTrimModule.TAG, "Bottom tabs filter ready");
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_BOTTOM_TABS", e);
            Log.w(DetailTrimModule.TAG, "Bottom tabs hook unavailable", e);
        }
        try {
            Class<?> titleBar = Class.forName(
                    "com.huawei.ui.commonui.titlebar.CustomTitleBar", false, loader);
            Executable setRight = titleBar.getDeclaredMethod("setRightSoftkeyVisibility", int.class);
            framework.hook(setRight).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (config.layout("hide.health.search")) {
                            Object[] args = chain.getArgs().toArray();
                            args[0] = View.GONE;
                            LinkageDiagnostics.mark("TRIM_RULE_APPLIED_HOME_SEARCH");
                            return chain.proceed(args);
                        }
                        return chain.proceed();
                    });
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_HOME_SEARCH", e);
            Log.w(DetailTrimModule.TAG, "Search softkey hook unavailable", e);
        }
    }

    private void hookBottomBadgeMethod(XposedInterface framework, Class<?> nav) {
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            try {
                Method badgeUpdate = nav.getMethod("c", int.class, boolean.class);
                hookBadgeToggle(framework, badgeUpdate);
                return;
            } catch (NoSuchMethodException ignored) {
            }
        }
        for (Method m : nav.getMethods()) {
            if (m.getParameterCount() == 2 && m.getReturnType() == void.class) {
                Class<?>[] p = m.getParameterTypes();
                if (p[0] == int.class && p[1] == boolean.class
                        && m.getDeclaringClass().getName().startsWith("com.huawei.uikit.")) {
                    hookBadgeToggle(framework, m);
                }
            }
        }
    }

    private void hookBadgeToggle(XposedInterface framework, Method m) {
        framework.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    if (config.layout("hide.bottom.badges")) {
                        Object[] args = chain.getArgs().toArray();
                        args[1] = false;
                        return chain.proceed(args);
                    }
                    return chain.proceed();
                });
    }

    private void applyBottomTabs(ViewGroup nav) {
        if (!config.isEnabled() || nav == null) return;
        for (int i = 0; i < nav.getChildCount(); i++) {
            View child = nav.getChildAt(i);
            String label = findTabLabel(child);
            String key = label == null ? null : BOTTOM_TAB_LABELS.get(label);
            if (key != null && config.layout(key)) {
                if (child.getVisibility() != View.GONE) {
                    child.setVisibility(View.GONE);
                }
            }
        }
    }

    private void redistributeBottomTabs(ViewGroup nav) {
        if (!config.isEnabled() || nav == null) return;
        int total = nav.getChildCount();
        int visibleCount = 0;
        for (int i = 0; i < total; i++) {
            if (nav.getChildAt(i).getVisibility() != View.GONE) visibleCount++;
        }
        if (visibleCount == 0 || visibleCount == total) return;
        int contentWidth = nav.getWidth() - nav.getPaddingLeft() - nav.getPaddingRight();
        if (contentWidth <= 0) return;
        int slot = contentWidth / visibleCount;
        int left = nav.getPaddingLeft();
        int seen = 0;
        for (int i = 0; i < total; i++) {
            View child = nav.getChildAt(i);
            if (child.getVisibility() == View.GONE) continue;
            seen++;
            int childRight = (seen == visibleCount)
                    ? nav.getWidth() - nav.getPaddingRight()
                    : left + slot;
            int w = childRight - left;
            int h = child.getBottom() - child.getTop();
            if (w > 0 && h > 0) {
                if (child.getMeasuredWidth() != w || child.getMeasuredHeight() != h) {
                    child.measure(
                            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                }
                if (child.getLeft() != left || child.getRight() != childRight) {
                    child.layout(left, child.getTop(), childRight, child.getBottom());
                }
            }
            left = childRight;
        }
    }

    private static String findTabLabel(View view) {
        Object cached = view.getTag(0x7F0A9909);
        if (cached instanceof String) return (String) cached;
        String found = findTabLabelWalk(view);
        if (found != null) view.setTag(0x7F0A9909, found);
        return found;
    }

    private static String findTabLabelWalk(View view) {
        if (view instanceof TextView) {
            CharSequence t = ((TextView) view).getText();
            if (t != null) {
                String s = t.toString().trim();
                if (!s.isEmpty()) return s;
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                String found = findTabLabelWalk(vg.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void installPromotion(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> manager = resolveDailyMomentManager(loader);
            if (manager == null) return;
            Method notify = null;
            Method visible = null;
            if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION && "fkr".equals(manager.getName())) {
                notify = manager.getDeclaredMethod("a", int.class);
                visible = manager.getDeclaredMethod("g");
            } else {
                for (Method m : manager.getDeclaredMethods()) {
                    if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == int.class
                            && m.getReturnType() == void.class) {
                        notify = m;
                    } else if (m.getParameterCount() == 0 && m.getReturnType() == boolean.class
                            && Modifier.isPublic(m.getModifiers())) {
                        visible = m;
                    }
                }
            }
            if (notify != null) {
                framework.hook(notify).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (config.layout("hide.health.promotion")) {
                                int message = (Integer) chain.getArg(0);
                                if (message == 201 || message == 202) return null;
                            }
                            return chain.proceed();
                        });
            }
            if (visible != null) {
                framework.hook(visible).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> config.layout("hide.health.promotion") ? false : chain.proceed());
            }
        } catch (ReflectiveOperationException e) {
            Log.w(DetailTrimModule.TAG, "Daily Moment card gate unavailable", e);
        }
    }

    private Class<?> resolveDailyMomentManager(ClassLoader loader) {
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            try {
                return Class.forName("fkr", false, loader);
            } catch (ClassNotFoundException ignored) {
            }
        }
        try {
            Class<?> receiver = Class.forName(
                    "com.huawei.health.functionsetcard.dailymoment.operation.TimeTickReceiver",
                    false, loader);
            for (Constructor<?> c : receiver.getDeclaredConstructors()) {
                if (c.getParameterCount() == 1) {
                    Class<?> p = c.getParameterTypes()[0];
                    if (p != Context.class && !p.getName().startsWith("android.")) {
                        return p;
                    }
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        try {
            Class<?> fsa = Class.forName(
                    "com.huawei.health.functionsetcard.FunctionSetViewAdapter", false, loader);
            for (Field f : fsa.getDeclaredFields()) {
                Class<?> t = f.getType();
                if (!t.isPrimitive() && !t.getName().startsWith("java.")
                        && !t.getName().startsWith("android.")
                        && !t.getName().startsWith("com.huawei.")) {
                    return t;
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
        return null;
    }

    private void hookList(XposedInterface framework, Executable method, int index) {
        framework.hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object input = chain.getArg(index);
                    if (!(input instanceof List)) return chain.proceed();
                    List<?> cards = (List<?>) input;
                    List<?> filtered = filter(cards);
                    if (filtered == cards) return chain.proceed();
                    Object[] args = chain.getArgs().toArray();
                    args[index] = filtered;
                    return chain.proceed(args);
                });
    }

    private List<?> filter(List<?> cards) {
        if (!config.isEnabled()) return cards;
        List<Object> kept = null;
        for (int index = 0; index < cards.size(); index++) {
            Object card = cards.get(index);
            String key = card == null ? null : CARD_SWITCHES.get(card.getClass().getName());
            if (key != null && config.layout(key)) {
                if (kept == null) kept = new ArrayList<>(cards.subList(0, index));
            } else if (kept != null) {
                kept.add(card);
            }
        }
        return kept == null ? cards : kept;
    }
}
