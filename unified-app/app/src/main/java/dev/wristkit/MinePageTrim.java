package dev.wristkit;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.os.Bundle;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import dev.wristkit.ui.InAppMiuixHost;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.github.libxposed.api.XposedInterface;

final class MinePageTrim {
    private static final String USERPROFILE = "com.huawei.ui.main.stories.userprofile.";

    private static final Map<String, String> HEADER_IDS = new HashMap<>();
    private static final Map<String, String> GRID_CARD_NAMES = new HashMap<>();
    private static final Map<Integer, String> RES_ID_SWITCHES = new HashMap<>();
    private static final Map<String, String> ROW_TEXT_SWITCHES = new HashMap<>();
    private static final Map<String, String> ROW_STRING_KEYS = new HashMap<>();
    private static final Set<Integer> MARKETING_POSITIONS = new HashSet<>(Arrays.asList(4168, 9013));
    private static final List<String> BADGE_VIEW_IDS = Arrays.asList(
            "txt_message_count_new",
            "rank_red_point",
            "kaka_to_be_collected_text",
            "list_content_red_point",
            "mymedal_red_point",
            "number_red_dot",
            "number_red_dot_text",
            "item_channel_red_point",
            "item_channel_red_point_vertical"
    );

    static {
        HEADER_IDS.put("rl_actionbar_right", "hide.mine.messages");
        HEADER_IDS.put("rl_message_new", "hide.mine.messages");
        HEADER_IDS.put("account_center_customheadview", "hide.mine.account");
        HEADER_IDS.put("head_layout", "hide.mine.account");
        HEADER_IDS.put("vip_layout", "hide.mine.vip");
        HEADER_IDS.put("member_benefit_container", "hide.mine.vip");

        GRID_CARD_NAMES.put("MyGroupCardData", "hide.mine.group");
        GRID_CARD_NAMES.put("MyFamilyHealthCardData", "hide.mine.family");
        GRID_CARD_NAMES.put("AnnualFlagCardData", "hide.mine.annual_goal");
        GRID_CARD_NAMES.put("MyReportCardData", "hide.mine.reports");

        RES_ID_SWITCHES.put(2130842124, "hide.mine.medals");
        RES_ID_SWITCHES.put(2130843099, "hide.mine.achievements");
        RES_ID_SWITCHES.put(2130842126, "hide.mine.data");
        RES_ID_SWITCHES.put(2130837547, "hide.mine.courses_plans");
        RES_ID_SWITCHES.put(2130846650, "hide.mine.courses_plans");
        RES_ID_SWITCHES.put(2130842474, "hide.mine.activities");
        RES_ID_SWITCHES.put(2130838797, "hide.mine.routes");
        RES_ID_SWITCHES.put(2130842082, "hide.mine.profile");
        RES_ID_SWITCHES.put(2130851697, "hide.mine.profile");
        RES_ID_SWITCHES.put(2130842626, "hide.mine.orders");
        RES_ID_SWITCHES.put(2130845567, "hide.mine.assets_rewards");
        RES_ID_SWITCHES.put(2130838151, "hide.mine.assets_rewards");
        RES_ID_SWITCHES.put(2130843648, "hide.mine.ihealth_labs");
        RES_ID_SWITCHES.put(2130841974, "hide.mine.settings");
        RES_ID_SWITCHES.put(2130844583, "hide.mine.privacy");
        RES_ID_SWITCHES.put(2130844165, "hide.mine.help");
        RES_ID_SWITCHES.put(2130842650, "hide.mine.help");
        RES_ID_SWITCHES.put(2130842398, "hide.mine.feedback");
        RES_ID_SWITCHES.put(2130844659, "hide.mine.feedback");
        RES_ID_SWITCHES.put(2130837648, "hide.mine.update");
        RES_ID_SWITCHES.put(2130842026, "hide.mine.about");

        ROW_TEXT_SWITCHES.put("我的勋章", "hide.mine.medals");
        ROW_TEXT_SWITCHES.put("勋章", "hide.mine.medals");
        ROW_TEXT_SWITCHES.put("我的成就", "hide.mine.achievements");
        ROW_TEXT_SWITCHES.put("我的数据", "hide.mine.data");
        ROW_TEXT_SWITCHES.put("课程与计划", "hide.mine.courses_plans");
        ROW_TEXT_SWITCHES.put("我的计划", "hide.mine.courses_plans");
        ROW_TEXT_SWITCHES.put("我的活动", "hide.mine.activities");
        ROW_TEXT_SWITCHES.put("我的路线", "hide.mine.routes");
        ROW_TEXT_SWITCHES.put("个人资料", "hide.mine.profile");
        ROW_TEXT_SWITCHES.put("我的订单", "hide.mine.orders");
        ROW_TEXT_SWITCHES.put("订单管理", "hide.mine.orders");
        ROW_TEXT_SWITCHES.put("我的资产", "hide.mine.assets_rewards");
        ROW_TEXT_SWITCHES.put("我的奖品", "hide.mine.assets_rewards");
        ROW_TEXT_SWITCHES.put("iHealth Labs", "hide.mine.ihealth_labs");
        ROW_TEXT_SWITCHES.put("创新研究实验室", "hide.mine.ihealth_labs");
        ROW_TEXT_SWITCHES.put("设置", "hide.mine.settings");
        ROW_TEXT_SWITCHES.put("隐私管理", "hide.mine.privacy");
        ROW_TEXT_SWITCHES.put("隐私中心", "hide.mine.privacy");
        ROW_TEXT_SWITCHES.put("帮助与客服", "hide.mine.help");
        ROW_TEXT_SWITCHES.put("帮助", "hide.mine.help");
        ROW_TEXT_SWITCHES.put("问题与建议", "hide.mine.feedback");
        ROW_TEXT_SWITCHES.put("检查更新", "hide.mine.update");
        ROW_TEXT_SWITCHES.put("关于", "hide.mine.about");

        ROW_STRING_KEYS.put("IDS_user_profile_achieve_my_reward", "hide.mine.medals");
        ROW_STRING_KEYS.put("IDS_hwh_me_achieve_report", "hide.mine.achievements");
        ROW_STRING_KEYS.put("IDS_user_profile_health_show_my_data", "hide.mine.data");
        ROW_STRING_KEYS.put("sug_home_my_own_plans", "hide.mine.courses_plans");
        ROW_STRING_KEYS.put("IDS_title_course_plan", "hide.mine.courses_plans");
        ROW_STRING_KEYS.put("IDS_activity_social_my_activities", "hide.mine.activities");
        ROW_STRING_KEYS.put("IDS_hwh_my_route", "hide.mine.routes");
        ROW_STRING_KEYS.put("IDS_startup_set_user_info", "hide.mine.profile");
        ROW_STRING_KEYS.put("IDS_exhibition_info", "hide.mine.profile");
        ROW_STRING_KEYS.put("IDS_hwh_home_healthshop_featured_order_management", "hide.mine.orders");
        ROW_STRING_KEYS.put("IDS_my_assets", "hide.mine.assets_rewards");
        ROW_STRING_KEYS.put("IDS_my_award_my_award", "hide.mine.assets_rewards");
        ROW_STRING_KEYS.put("IDS_ihealth_labs", "hide.mine.ihealth_labs");
        ROW_STRING_KEYS.put("IDS_main_btn_state_settings", "hide.mine.settings");
        ROW_STRING_KEYS.put("IDS_hwh_privacy_center", "hide.mine.privacy");
        ROW_STRING_KEYS.put("IDS_hw_personal_cetenr_help_customer_service", "hide.mine.help");
        ROW_STRING_KEYS.put("IDS_hwh_health_vo2max_help", "hide.mine.help");
        ROW_STRING_KEYS.put("IDS_user_profile_questions_suggestions", "hide.mine.feedback");
        ROW_STRING_KEYS.put("IDS_user_profile_questions_suggestions_bata", "hide.mine.feedback");
        ROW_STRING_KEYS.put("IDS_hw_show_setting_detection_updates", "hide.mine.update");
        ROW_STRING_KEYS.put("IDS_settings_about", "hide.mine.about");
    }

    private final TrimConfig config;
    private final long hostVersion;
    private final Map<String, Integer> viewIdCache = new HashMap<>();
    private final Map<Integer, String> titleSwitchCache = new HashMap<>();
    private Method rowTitleMethod;
    private Method rowTypeMethod;
    private volatile boolean dataRowsHooked;

    MinePageTrim(TrimConfig config, long hostVersion) {
        this.config = config;
        this.hostVersion = hostVersion;
    }

    void install(XposedInterface framework, ClassLoader loader) {
        hookHeader(framework, loader);
        hookGrid(framework, loader);
        hookRows(framework, loader);
        hookMarketing(framework, loader);
        hookBadgesAndAdapterFallback(framework, loader);
        Log.i(DetailTrimModule.TAG, "Native MinePageTrim ready (dataRowsHooked=" + dataRowsHooked + ")");
    }

    private void hookHeader(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> cls = Class.forName(USERPROFILE + "activity.PersonalCenterFragment", false, loader);
            Executable onCreateView = cls.getDeclaredMethod(
                    "onCreateView", LayoutInflater.class, ViewGroup.class, Bundle.class);
            framework.hook(onCreateView).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (res instanceof View) {
                            applyHeaderAndBadges((View) res);
                        }
                        return res;
                    });
            Executable onResume = cls.getMethod("onResume");
            framework.hook(onResume).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (cls.isInstance(chain.getThisObject())) {
                            View v = getFragmentView(chain.getThisObject());
                            if (v != null) applyHeaderAndBadges(v);
                        }
                        return res;
                    });
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_MINE_PAGE", e);
            Log.w(DetailTrimModule.TAG, "PersonalCenterFragment hook unavailable", e);
        }
    }

    private void hookGrid(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> cls = Class.forName(USERPROFILE + "activity.PersonalGridAdapter", false, loader);
            Constructor<?> ctor = cls.getDeclaredConstructor(Context.class, List.class);
            framework.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object[] args = chain.getArgs().toArray();
                        if (args.length > 1 && args[1] instanceof List) {
                            args[1] = filterGridList((List<?>) args[1]);
                        }
                        return chain.proceed(args);
                    });

            boolean refreshHooked = false;
            if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
                try {
                    Method refresh = cls.getDeclaredMethod("a", List.class);
                    hookGridRefreshMethod(framework, refresh);
                    refreshHooked = true;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (!refreshHooked) {
                for (Method m : cls.getDeclaredMethods()) {
                    if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == List.class
                            && m.getReturnType() == void.class) {
                        hookGridRefreshMethod(framework, m);
                    }
                }
            }
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_MINE_GRID", e);
            Log.w(DetailTrimModule.TAG, "PersonalGridAdapter hook unavailable", e);
        }
    }

    private void hookGridRefreshMethod(XposedInterface framework, Method refresh) {
        framework.hook(refresh).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept(chain -> {
                    Object[] args = chain.getArgs().toArray();
                    if (args.length > 0 && args[0] instanceof List) {
                        args[0] = filterGridList((List<?>) args[0]);
                    }
                    return chain.proceed(args);
                });
    }

    private void hookRows(XposedInterface framework, ClassLoader loader) {
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            try {
                Class<?> rowCls = Class.forName("ymf", false, loader);
                rowTitleMethod = rowCls.getDeclaredMethod("e");
                rowTitleMethod.setAccessible(true);
                rowTypeMethod = rowCls.getDeclaredMethod("i");
                rowTypeMethod.setAccessible(true);

                Class<?> provider = Class.forName("ynx", false, loader);
                int hooked = 0;
                for (String methodName : new String[]{"l", "o"}) {
                    try {
                        Method m = provider.getDeclaredMethod(methodName);
                        framework.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                .intercept(chain -> {
                                    Object res = chain.proceed();
                                    if (res instanceof List && config.isEnabled()) {
                                        return filterRows((List<?>) res);
                                    }
                                    return res;
                                });
                        hooked++;
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                if (hooked > 0) {
                    dataRowsHooked = true;
                    return;
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }

        try {
            Class<?> frag = Class.forName(USERPROFILE + "activity.PersonalCenterFragment", false, loader);
            for (Field f : frag.getDeclaredFields()) {
                Class<?> cand = f.getType();
                if (cand.isPrimitive() || cand.getName().startsWith("java.")
                        || cand.getName().startsWith("android.")
                        || cand.getName().startsWith("androidx.")) {
                    continue;
                }
                List<Method> listBuilders = new ArrayList<>();
                for (Method m : cand.getDeclaredMethods()) {
                    if (m.getParameterCount() == 0 && m.getReturnType() == List.class) {
                        listBuilders.add(m);
                    }
                }
                if (listBuilders.size() >= 2) {
                    for (Method m : listBuilders) {
                        framework.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                                .intercept(chain -> {
                                    Object res = chain.proceed();
                                    if (res instanceof List && config.isEnabled()
                                            && ensureRowBeanMethods((List<?>) res)) {
                                        dataRowsHooked = true;
                                        return filterRows((List<?>) res);
                                    }
                                    return res;
                                });
                    }
                    break;
                }
            }
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private synchronized boolean ensureRowBeanMethods(List<?> rows) {
        if (rowTitleMethod != null) return true;
        if (rows == null || rows.isEmpty()) return false;
        Object sample = null;
        for (Object item : rows) {
            if (item != null) {
                sample = item;
                break;
            }
        }
        if (sample == null) return false;
        Class<?> cls = sample.getClass();
        if (cls == String.class || cls == Integer.class) return false;

        List<Method> intGetters = new ArrayList<>();
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterCount() == 0 && m.getReturnType() == int.class) {
                m.setAccessible(true);
                intGetters.add(m);
            }
        }
        for (Method m : intGetters) {
            for (Object item : rows) {
                int val = invokeInt(m, item);
                if (val > 0x7f000000 && switchForTitleRes(val) != null) {
                    rowTitleMethod = m;
                    break;
                }
            }
            if (rowTitleMethod != null) break;
        }
        if (rowTitleMethod == null) return false;

        for (Method m : intGetters) {
            if (m == rowTitleMethod) continue;
            boolean looksLikeType = true;
            boolean sawOne = false;
            for (Object item : rows) {
                int v = invokeInt(m, item);
                if (v < 0 || v > 30) {
                    looksLikeType = false;
                    break;
                }
                if (v == 1) sawOne = true;
            }
            if (looksLikeType && sawOne) {
                rowTypeMethod = m;
                break;
            }
        }
        return true;
    }

    private void hookMarketing(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> cb = Class.forName(
                    USERPROFILE + "activity.PersonalCenterRecyclerViewAdapter$c$2", false, loader);
            Method onSuccess = cb.getDeclaredMethod("d", Map.class);
            framework.hook(onSuccess).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (!config.layout("hide.mine.marketing")) {
                            return chain.proceed();
                        }
                        Object arg0 = chain.getArg(0);
                        if (!(arg0 instanceof Map)) return chain.proceed();
                        Map<?, ?> src = (Map<?, ?>) arg0;
                        Map<Object, Object> filtered = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> e : src.entrySet()) {
                            if (!MARKETING_POSITIONS.contains(e.getKey())) {
                                filtered.put(e.getKey(), e.getValue());
                            }
                        }
                        Object[] args = chain.getArgs().toArray();
                        args[0] = filtered;
                        return chain.proceed(args);
                    });
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private void hookBadgesAndAdapterFallback(XposedInterface framework, ClassLoader loader) {
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            try {
                Class<?> frag = Class.forName(USERPROFILE + "activity.PersonalCenterFragment", false, loader);
                Method msgCount = frag.getDeclaredMethod("a", int.class);
                framework.hook(msgCount).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object res = chain.proceed();
                            if (config.layout("hide.mine.badges")) {
                                View v = getFragmentView(chain.getThisObject());
                                if (v != null) hideBadges(v);
                            }
                            return res;
                        });
            } catch (ReflectiveOperationException ignored) {
            }
            try {
                Class<?> head = Class.forName(USERPROFILE + "scroll.CustomHeadView", false, loader);
                Method rank = head.getDeclaredMethod("b", int.class, boolean.class);
                framework.hook(rank).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object res = chain.proceed();
                            if (config.layout("hide.mine.badges") && chain.getThisObject() instanceof View) {
                                hideBadges((View) chain.getThisObject());
                            }
                            return res;
                        });
                Method kaka = head.getDeclaredMethod("d", int.class);
                framework.hook(kaka).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object res = chain.proceed();
                            if (config.layout("hide.mine.badges") && chain.getThisObject() instanceof View) {
                                hideBadges((View) chain.getThisObject());
                            }
                            return res;
                        });
            } catch (ReflectiveOperationException ignored) {
            }
            try {
                Class<?> gridVh = Class.forName(
                        USERPROFILE + "card.PersonalGridCardViewHolder", false, loader);
                Method update = gridVh.getDeclaredMethod("e", boolean.class);
                framework.hook(update).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            if (config.layout("hide.mine.badges")) {
                                Object[] args = chain.getArgs().toArray();
                                args[0] = false;
                                Object res = chain.proceed(args);
                                View itemView = extractItemView(chain.getThisObject());
                                if (itemView != null) hideBadges(itemView);
                                return res;
                            }
                            return chain.proceed();
                        });
            } catch (ReflectiveOperationException ignored) {
            }
        }

        try {
            Class<?> adapter = Class.forName(
                    USERPROFILE + "activity.PersonalCenterRecyclerViewAdapter", false, loader);
            Class<?> vh = Class.forName(
                    "androidx.recyclerview.widget.RecyclerView$ViewHolder", false, loader);
            Method bind = adapter.getMethod("onBindViewHolder", vh, int.class);
            framework.hook(bind).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        Object holder = chain.getArg(0);
                        View itemView = extractItemView(holder);
                        if (itemView != null) {
                            bindAboutLongPressEntry(itemView);
                            if (config.isEnabled()) {
                                if (config.layout("hide.mine.badges")) {
                                    hideBadges(itemView);
                                }
                                if (config.layout("hide.mine.account")) {
                                    hideById(itemView, "account_center_customheadview");
                                    hideById(itemView, "head_layout");
                                }
                                if (config.layout("hide.mine.vip")) {
                                    hideById(itemView, "vip_layout");
                                    hideById(itemView, "member_benefit_container");
                                }
                                if (!dataRowsHooked) {
                                    applyViewLevelRowFallback(itemView);
                                }
                            }
                        }
                        return res;
                    });
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static final int TAG_ABOUT_LONG_PRESS = 0x7F0A990B;
    private static final View.OnLongClickListener ABOUT_LONG_CLICK_LISTENER = v -> {
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        Activity act = unwrapActivity(v.getContext());
        if (act != null) {
            LinkageDiagnostics.mark("TRIM_ABOUT_SETTINGS_OPENED");
            InAppMiuixHost.openFromHostAbout(act);
            return true;
        }
        return false;
    };

    private void bindAboutLongPressEntry(View itemView) {
        if (isAboutRow(itemView)) {
            attachLongPressRecursive(itemView);
            itemView.setTag(TAG_ABOUT_LONG_PRESS, Boolean.TRUE);
        } else if (itemView.getTag(TAG_ABOUT_LONG_PRESS) != null) {
            clearLongPressRecursive(itemView);
            itemView.setTag(TAG_ABOUT_LONG_PRESS, null);
        }
    }

    private boolean isAboutRow(View view) {
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null) {
                String t = cs.toString().trim();
                if ("关于".equals(t) || "About".equalsIgnoreCase(t)) return true;
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (isAboutRow(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static void attachLongPressRecursive(View root) {
        boolean attachedToClickable = attachToClickableTargets(root);
        if (!attachedToClickable) {
            root.setOnLongClickListener(ABOUT_LONG_CLICK_LISTENER);
        }
    }

    private static boolean attachToClickableTargets(View view) {
        boolean found = false;
        if (view.isClickable()) {
            view.setOnLongClickListener(ABOUT_LONG_CLICK_LISTENER);
            found = true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (attachToClickableTargets(vg.getChildAt(i))) {
                    found = true;
                }
            }
        }
        return found;
    }

    private static void clearLongPressRecursive(View view) {
        view.setOnLongClickListener(null);
        view.setLongClickable(false);
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                clearLongPressRecursive(vg.getChildAt(i));
            }
        }
    }

    private static Activity unwrapActivity(Context ctx) {
        Context cur = ctx;
        while (cur instanceof ContextWrapper) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
        }
        return null;
    }

    private void applyViewLevelRowFallback(View itemView) {
        String matchedSwitch = findRowSwitchInView(itemView);
        if (matchedSwitch != null && config.layout(matchedSwitch)) {
            collapseItemView(itemView);
        } else if (itemView.getTag(0x7F0A990A) != null) {
            restoreItemView(itemView);
        }
    }

    private String findRowSwitchInView(View view) {
        if (view instanceof TextView) {
            CharSequence cs = ((TextView) view).getText();
            if (cs != null && cs.length() > 0 && cs.length() <= 20) {
                String sw = ROW_TEXT_SWITCHES.get(cs.toString().trim());
                if (sw != null) return sw;
            }
        } else if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                String sw = findRowSwitchInView(vg.getChildAt(i));
                if (sw != null) return sw;
            }
        }
        return null;
    }

    private static void collapseItemView(View view) {
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (view.getTag(0x7F0A990A) == null && lp != null) {
            int[] saved = new int[]{
                    lp.height,
                    lp instanceof ViewGroup.MarginLayoutParams ? ((ViewGroup.MarginLayoutParams) lp).topMargin : 0,
                    lp instanceof ViewGroup.MarginLayoutParams ? ((ViewGroup.MarginLayoutParams) lp).bottomMargin : 0,
                    view.getPaddingTop(),
                    view.getPaddingBottom()
            };
            view.setTag(0x7F0A990A, saved);
        }
        view.setVisibility(View.GONE);
        if (lp != null) {
            lp.height = 0;
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) lp).topMargin = 0;
                ((ViewGroup.MarginLayoutParams) lp).bottomMargin = 0;
            }
            view.setLayoutParams(lp);
        }
        view.setPadding(view.getPaddingLeft(), 0, view.getPaddingRight(), 0);
    }

    private static void restoreItemView(View view) {
        Object tag = view.getTag(0x7F0A990A);
        if (!(tag instanceof int[])) return;
        int[] saved = (int[]) tag;
        view.setTag(0x7F0A990A, null);
        view.setVisibility(View.VISIBLE);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null) {
            lp.height = saved[0];
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ((ViewGroup.MarginLayoutParams) lp).topMargin = saved[1];
                ((ViewGroup.MarginLayoutParams) lp).bottomMargin = saved[2];
            }
            view.setLayoutParams(lp);
        }
        view.setPadding(view.getPaddingLeft(), saved[3], view.getPaddingRight(), saved[4]);
    }

    private List<Object> filterGridList(List<?> input) {
        if (!config.isEnabled()) return new ArrayList<>(input);
        List<Object> kept = new ArrayList<>(input.size());
        for (Object item : input) {
            if (item == null) continue;
            String cardName = invokeCardName(item);
            String key = cardName != null ? GRID_CARD_NAMES.get(cardName) : null;
            if (key == null || !config.layout(key)) {
                kept.add(item);
            }
        }
        return kept;
    }

    private List<Object> filterRows(List<?> input) {
        List<Object> survivors = new ArrayList<>(input.size());
        for (Object item : input) {
            if (item == null) continue;
            int titleResId = invokeInt(rowTitleMethod, item);
            String key = switchForTitleRes(titleResId);
            if (key == null || !config.layout(key)) {
                survivors.add(item);
            }
        }
        if (rowTypeMethod == null) return survivors;
        List<Object> cleaned = new ArrayList<>(survivors.size());
        List<Object> pendingDividers = new ArrayList<>();
        for (Object item : survivors) {
            int type = invokeInt(rowTypeMethod, item);
            if (type == 1) {
                pendingDividers.add(item);
            } else {
                if (!pendingDividers.isEmpty()) {
                    Object titledHeader = null;
                    for (int i = pendingDividers.size() - 1; i >= 0; i--) {
                        Object d = pendingDividers.get(i);
                        if (invokeInt(rowTitleMethod, d) > 0) {
                            titledHeader = d;
                            break;
                        }
                    }
                    if (titledHeader != null) {
                        cleaned.add(titledHeader);
                    } else if (!cleaned.isEmpty()) {
                        cleaned.add(pendingDividers.get(pendingDividers.size() - 1));
                    }
                    pendingDividers.clear();
                }
                cleaned.add(item);
            }
        }
        return cleaned;
    }

    private String switchForTitleRes(int resId) {
        if (resId <= 0) return null;
        if (titleSwitchCache.containsKey(resId)) {
            return titleSwitchCache.get(resId);
        }
        String sw = null;
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            sw = RES_ID_SWITCHES.get(resId);
        }
        if (sw == null) {
            try {
                String text = config.app().getResources().getString(resId).trim();
                sw = ROW_TEXT_SWITCHES.get(text);
            } catch (Resources.NotFoundException ignored) {
            }
        }
        if (sw == null) {
            try {
                String entry = config.app().getResources().getResourceEntryName(resId);
                sw = ROW_STRING_KEYS.get(entry);
            } catch (Resources.NotFoundException ignored) {
            }
        }
        titleSwitchCache.put(resId, sw);
        return sw;
    }

    private void applyHeaderAndBadges(View root) {
        if (!config.isEnabled()) return;
        for (Map.Entry<String, String> entry : HEADER_IDS.entrySet()) {
            if (config.layout(entry.getValue())) {
                hideById(root, entry.getKey());
            }
        }
        if (config.layout("hide.mine.badges")) {
            hideBadges(root);
        }
    }

    private void hideBadges(View root) {
        for (String name : BADGE_VIEW_IDS) {
            hideById(root, name);
        }
    }

    private void hideById(View root, String name) {
        int id = resolveViewId(name);
        if (id == 0) return;
        View v = root.findViewById(id);
        if (v != null && v.getVisibility() != View.GONE) {
            v.setVisibility(View.GONE);
        }
    }

    private int resolveViewId(String name) {
        Integer cached = viewIdCache.get(name);
        if (cached != null) return cached;
        int id = config.app().getResources().getIdentifier(name, "id", DetailTrimModule.HOST);
        viewIdCache.put(name, id);
        return id;
    }

    private static String invokeCardName(Object item) {
        try {
            Method m = item.getClass().getMethod("getCardName");
            Object res = m.invoke(item);
            return res instanceof String ? (String) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int invokeInt(Method m, Object target) {
        if (m == null || target == null) return 0;
        try {
            Object res = m.invoke(target);
            return res instanceof Integer ? (Integer) res : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static View extractItemView(Object holder) {
        if (holder == null) return null;
        try {
            Object v = holder.getClass().getField("itemView").get(holder);
            return v instanceof View ? (View) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static View getFragmentView(Object fragment) {
        if (fragment == null) return null;
        try {
            Method m = fragment.getClass().getMethod("getView");
            Object v = m.invoke(fragment);
            return v instanceof View ? (View) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
