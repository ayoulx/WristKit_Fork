package dev.wristkit;

import android.content.Context;
import android.content.res.Resources;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.TextView;

import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;

/**
 * Pure native, low-power, 120Hz-smooth Sport ("运动") page trimming with
 * cross-version runtime tab-bean signature discovery (zero OnPreDrawListener polling).
 */
final class SportPageTrim {
    private static final String TRACK = "com.huawei.ui.homehealth.runcard.trackfragments.";
    private static final int PAGE_RECOMMEND = 500001;
    private static final int PAGE_PLAN = 2;
    private static final int PAGE_OUTDOOR_RUN = 258;
    private static final int PAGE_INDOOR_RUN = 264;
    private static final int PAGE_YOGA = 137;
    private static final int PAGE_FITNESS = 10001;
    private static final int PAGE_WALK = 257;
    private static final int PAGE_CYCLING = 259;
    private static final int PAGE_GOLF = 286;
    private static final int PAGE_ROPE = 283;

    private static final Map<String, String> QUICK_ENTRY_TITLES = new HashMap<>();
    private static final Map<String, String> SECTION_TITLES = new HashMap<>();

    static {
        QUICK_ENTRY_TITLES.put("全部跑步课", "all_running");
        QUICK_ENTRY_TITLES.put("跑步拉伸", "running_stretch");
        QUICK_ENTRY_TITLES.put("智能训练", "smart_training");
        QUICK_ENTRY_TITLES.put("跑步燃脂", "running_burn");
        QUICK_ENTRY_TITLES.put("损伤防护", "injury_prevention");
        QUICK_ENTRY_TITLES.put("高尔夫课", "hide.sport.entry.golf");
        QUICK_ENTRY_TITLES.put("有氧跳绳", "aerobic_rope");
        QUICK_ENTRY_TITLES.put("达标自测", "fitness_test");
        QUICK_ENTRY_TITLES.put("跑步健走", "hide.sport.entry.walk_run");
        QUICK_ENTRY_TITLES.put("古法养生", "hide.sport.entry.traditional");
        QUICK_ENTRY_TITLES.put("增肌塑形", "hide.sport.entry.muscle");
        QUICK_ENTRY_TITLES.put("燃脂瘦身", "fat_burning");
        QUICK_ENTRY_TITLES.put("大师瑜伽", "hide.sport.entry.master_yoga");
        QUICK_ENTRY_TITLES.put("热汗舞蹈", "hide.sport.entry.dance");
        QUICK_ENTRY_TITLES.put("泰拳搏击", "hide.sport.entry.muay_thai");
        QUICK_ENTRY_TITLES.put("普拉提课", "hide.sport.entry.pilates");
        QUICK_ENTRY_TITLES.put("拉伸放松", "hide.sport.entry.stretch");
        QUICK_ENTRY_TITLES.put("舒展放松", "hide.sport.entry.stretch");
        QUICK_ENTRY_TITLES.put("骑行课程", "hide.sport.entry.cycling");
        QUICK_ENTRY_TITLES.put("蓝星环游", "hide.sport.entry.blue_star");
        QUICK_ENTRY_TITLES.put("跑力提升", "hide.sport.entry.run_power");

        SECTION_TITLES.put("最新上线", "hide.sport.latest");
        SECTION_TITLES.put("今日动一动", "hide.sport.today");
        SECTION_TITLES.put("更多好课", "hide.sport.more_courses");
        SECTION_TITLES.put("明星教练", "hide.sport.coaches");
        SECTION_TITLES.put("跑步必练", "hide.sport.run.training");
        SECTION_TITLES.put("我的瑜伽课程", "my_yoga");
        SECTION_TITLES.put("即刻舒缓放松", "relax");
        SECTION_TITLES.put("唤醒身体活力", "awaken");
        SECTION_TITLES.put("练完睡个好觉", "sleep");
        SECTION_TITLES.put("塑形气质提升", "shape");
        SECTION_TITLES.put("热辣高效瘦身", "burn");
        SECTION_TITLES.put("我的健身课程", "hide.sport.fitness.my_courses");
        SECTION_TITLES.put("一周五练计划", "hide.sport.fitness.weekly_plan");
        SECTION_TITLES.put("热门减脂计划", "fat_loss_plans");
        SECTION_TITLES.put("推荐好课", "recommended");
        SECTION_TITLES.put("健身计划", "fitness_plans");
        SECTION_TITLES.put("动作库", "exercise_library");
        SECTION_TITLES.put("热身拉伸专区", "warmup_stretch");
        SECTION_TITLES.put("骑行必备", "cycling_essentials");
        SECTION_TITLES.put("进阶专区", "advanced");
        SECTION_TITLES.put("高尔夫球场模式使用指南", "guide");
        SECTION_TITLES.put("职业球手的高尔夫秘籍", "pro_tips");
        SECTION_TITLES.put("跳绳必备", "rope_essentials");
        SECTION_TITLES.put("跳绳挑战", "rope_challenges");
        SECTION_TITLES.put("跳绳精选好课", "rope_courses");
        SECTION_TITLES.put("跳绳小知识", "rope_knowledge");
    }

    /** 这些推广段默认即精简（与横幅一致），用户可在设置里单独放行。 */
    private static final java.util.Set<String> DEFAULT_HIDDEN_SECTIONS =
            new java.util.HashSet<>(java.util.Arrays.asList("rope_courses", "rope_knowledge"));

    private final TrimConfig config;
    private final long hostVersion;
    private final Map<String, Integer> idCache = new HashMap<>();
    private final Map<Object, Integer> fragmentPageIds = new WeakHashMap<>();
    private final Map<Object, String> fragmentTitles = new WeakHashMap<>();
    private final Map<View, Integer> rootViewPageIds = new WeakHashMap<>();
    private final Map<View, Integer> rvCutoffPos = new WeakHashMap<>();

    // Pre-resolved hot-path view IDs (zero string lookup during scroll/layout)
    private int idFitnessRv;
    private int idNormalView;
    private int idSection45;
    private int idBannerRoot;
    private int idBannerPager;
    private int idBannerCantLoop;
    private int idBannerGeneric;
    private int idBannerGenericCantLoop;
    private int idQuickEntryRoot;
    private int idQuickEntryTitle;
    private int idMarketingGrid;
    private int idHeaderTitle;
    private int idSubHeaderTitle;
    private int idItemTitle;

    private Class<?> fragmentBaseClass;
    private volatile Class<?> resolvedBeanClass;
    private Method tabIdMethod;
    private Method tabFragmentMethod;
    private Field tabTitleField;
    private Method tabTitleMethod;
    private Field currentTabField;
    private Field tabsListField;
    private Field addBeanField;
    private Method rvGetChildAdapterPos;
    private boolean loggedTabs;

    SportPageTrim(TrimConfig config, long hostVersion) {
        this.config = config;
        this.hostVersion = hostVersion;
    }

    void install(XposedInterface framework, ClassLoader loader) {
        preloadHotIds();
        initReflection(loader);
        hookSportEntrance(framework, loader);
        hookKnitSubPages(framework, loader);
        config.addListener(rvCutoffPos::clear);
        Log.i(DetailTrimModule.TAG, "Native SportPageTrim ready (event-driven, cross-version)");
    }

    private void preloadHotIds() {
        Resources res = config.app().getResources();
        idFitnessRv = res.getIdentifier("fitness_main_rv", "id", DetailTrimModule.HOST);
        idNormalView = res.getIdentifier("normal_view", "id", DetailTrimModule.HOST);
        idSection45 = res.getIdentifier("section4_5_layout", "id", DetailTrimModule.HOST);
        idBannerRoot = res.getIdentifier("view_sport_banner_root", "id", DetailTrimModule.HOST);
        idBannerPager = res.getIdentifier("view_pager_sport_banner", "id", DetailTrimModule.HOST);
        idBannerCantLoop = res.getIdentifier("view_pager_sport_banner_cant_loop", "id", DetailTrimModule.HOST);
        idBannerGeneric = res.getIdentifier("view_pager_banner", "id", DetailTrimModule.HOST);
        idBannerGenericCantLoop = res.getIdentifier("view_pager_banner_cant_loop", "id", DetailTrimModule.HOST);
        idQuickEntryRoot = res.getIdentifier("item_quick_entry_root_layout", "id", DetailTrimModule.HOST);
        idQuickEntryTitle = res.getIdentifier("item_quick_entry_title", "id", DetailTrimModule.HOST);
        idMarketingGrid = res.getIdentifier("layout_marketing_grid", "id", DetailTrimModule.HOST);
        idHeaderTitle = res.getIdentifier("header_title", "id", DetailTrimModule.HOST);
        idSubHeaderTitle = res.getIdentifier("hwsubheader_title_left", "id", DetailTrimModule.HOST);
        idItemTitle = res.getIdentifier("item_title", "id", DetailTrimModule.HOST);
    }

    private void initReflection(ClassLoader loader) {
        try {
            fragmentBaseClass = Class.forName("androidx.fragment.app.Fragment", false, loader);
        } catch (ReflectiveOperationException ignored) {
        }
        try {
            Class<?> rv = Class.forName("androidx.recyclerview.widget.RecyclerView", false, loader);
            rvGetChildAdapterPos = rv.getMethod("getChildAdapterPosition", View.class);
        } catch (ReflectiveOperationException ignored) {
        }
        if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
            try {
                Class<?> rzu = Class.forName("rzu", false, loader);
                tabIdMethod = rzu.getDeclaredMethod("b");
                tabIdMethod.setAccessible(true);
                tabFragmentMethod = rzu.getDeclaredMethod("a");
                tabFragmentMethod.setAccessible(true);
                tabTitleField = rzu.getDeclaredField("g");
                tabTitleField.setAccessible(true);
                resolvedBeanClass = rzu;
            } catch (ReflectiveOperationException ignored) {
            }
            try {
                Class<?> entrance = Class.forName(TRACK + "SportEntranceFragment", false, loader);
                currentTabField = entrance.getDeclaredField("ca");
                currentTabField.setAccessible(true);
                tabsListField = entrance.getDeclaredField("w");
                tabsListField.setAccessible(true);
            } catch (ReflectiveOperationException ignored) {
            }
        }
    }

    private synchronized void ensureBeanResolved(Class<?> beanCls) {
        if (beanCls == null || beanCls == resolvedBeanClass) return;
        if (tabIdMethod != null && tabIdMethod.getDeclaringClass().isAssignableFrom(beanCls)) return;
        Method foundFrag = null;
        Method foundId = null;
        Method foundTitleGetter = null;
        for (Method m : beanCls.getDeclaredMethods()) {
            if (m.getParameterCount() != 0) continue;
            Class<?> rt = m.getReturnType();
            if (fragmentBaseClass != null && fragmentBaseClass.isAssignableFrom(rt)) {
                if (foundFrag == null || "a".equals(m.getName())) foundFrag = m;
            } else if (rt == int.class) {
                if (foundId == null || "b".equals(m.getName())) foundId = m;
            } else if (rt == String.class) {
                if (foundTitleGetter == null) foundTitleGetter = m;
            }
        }
        Field foundTitle = null;
        for (Field f : beanCls.getDeclaredFields()) {
            if (f.getType() == String.class) {
                if (foundTitle == null || "g".equals(f.getName())) foundTitle = f;
            }
        }
        if (foundId != null) {
            foundId.setAccessible(true);
            tabIdMethod = foundId;
        }
        if (foundFrag != null) {
            foundFrag.setAccessible(true);
            tabFragmentMethod = foundFrag;
        }
        if (foundTitle != null) {
            foundTitle.setAccessible(true);
            tabTitleField = foundTitle;
        } else if (foundTitleGetter != null) {
            foundTitleGetter.setAccessible(true);
            tabTitleMethod = foundTitleGetter;
        }
        resolvedBeanClass = beanCls;
    }

    private void hookSportEntrance(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> entrance = Class.forName(TRACK + "SportEntranceFragment", false, loader);

            List<Method> arrayListSetters = new ArrayList<>();
            List<Method> listSetters = new ArrayList<>();
            List<Method> jumpMethods = new ArrayList<>();

            if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
                try { arrayListSetters.add(entrance.getDeclaredMethod("b", ArrayList.class)); } catch (NoSuchMethodException ignored) {}
                try { listSetters.add(entrance.getDeclaredMethod("e", List.class)); } catch (NoSuchMethodException ignored) {}
                try { jumpMethods.add(entrance.getDeclaredMethod("e", Context.class, int.class)); } catch (NoSuchMethodException ignored) {}
            }
            if (arrayListSetters.isEmpty() || listSetters.isEmpty() || jumpMethods.isEmpty()) {
                for (Method m : entrance.getDeclaredMethods()) {
                    if (m.getReturnType() != void.class) continue;
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length == 1 && p[0] == ArrayList.class && arrayListSetters.isEmpty()) {
                        arrayListSetters.add(m);
                    } else if (p.length == 1 && p[0] == List.class && listSetters.isEmpty()) {
                        listSetters.add(m);
                    } else if (p.length == 2 && p[0] == Context.class && p[1] == int.class && jumpMethods.isEmpty()) {
                        jumpMethods.add(m);
                    }
                }
            }

            for (Method setTabs : arrayListSetters) {
                framework.hook(setTabs).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object arg = chain.getArg(0);
                            if (arg instanceof ArrayList && isTabBeanList((List<?>) arg)) {
                                ArrayList<?> filtered = filterTabs((ArrayList<?>) arg);
                                Object[] args = chain.getArgs().toArray();
                                args[0] = filtered;
                                return chain.proceed(args);
                            }
                            return chain.proceed();
                        });
            }

            for (Method setOrder : listSetters) {
                framework.hook(setOrder).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object arg = chain.getArg(0);
                            if (arg instanceof List && isTabBeanList((List<?>) arg)) {
                                ArrayList<?> filtered = filterTabs((List<?>) arg);
                                Object[] args = chain.getArgs().toArray();
                                args[0] = filtered;
                                fixCurrentTab(chain.getThisObject(), filtered);
                                return chain.proceed(args);
                            }
                            return chain.proceed();
                        });
            }

            for (Method jump : jumpMethods) {
                framework.hook(jump).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept(chain -> {
                            Object arg1 = chain.getArg(1);
                            if (arg1 instanceof Integer && config.isSportTabHidden((Integer) arg1)) {
                                int fallback = firstVisibleTab(chain.getThisObject());
                                if (fallback > 0) {
                                    Object[] args = chain.getArgs().toArray();
                                    args[1] = fallback;
                                    return chain.proceed(args);
                                }
                            }
                            return chain.proceed();
                        });
            }

            if (hostVersion == DetailTrimModule.VERIFIED_HOST_VERSION) {
                try {
                    Class<?> addRun = Class.forName(TRACK + "SportEntranceFragment$27", false, loader);
                    addBeanField = addRun.getDeclaredField("c");
                    addBeanField.setAccessible(true);
                    Method run = addRun.getDeclaredMethod("run");
                    framework.hook(run).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept(chain -> {
                                Object bean = addBeanField.get(chain.getThisObject());
                                Integer id = tabId(bean);
                                if (id != null) {
                                    recordTabBean(bean, id);
                                    if (config.isSportTabHidden(id)) return null;
                                }
                                return chain.proceed();
                            });
                } catch (ReflectiveOperationException ignored) {
                }
            }

            Executable onCreateView = entrance.getDeclaredMethod(
                    "onCreateView", LayoutInflater.class, ViewGroup.class, Bundle.class);
            framework.hook(onCreateView).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (res instanceof View) applyTopBar((View) res);
                        return res;
                    });
            Executable onResume = entrance.getMethod("onResume");
            framework.hook(onResume).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (entrance.isInstance(chain.getThisObject())) {
                            View v = getFragmentView(chain.getThisObject());
                            if (v != null) applyTopBar(v);
                        }
                        return res;
                    });
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_SPORT_ENTRANCE", e);
            Log.w(DetailTrimModule.TAG, "SportEntranceFragment hooks unavailable", e);
        }
    }

    private boolean isTabBeanList(List<?> list) {
        if (list == null || list.isEmpty()) return true;
        Object first = null;
        for (Object item : list) {
            if (item != null) {
                first = item;
                break;
            }
        }
        if (first == null) return true;
        Class<?> cls = first.getClass();
        if (cls == String.class || cls == Integer.class || View.class.isAssignableFrom(cls)) {
            return false;
        }
        ensureBeanResolved(cls);
        return tabIdMethod != null && tabIdMethod.getDeclaringClass().isAssignableFrom(cls);
    }

    private void hookKnitSubPages(XposedInterface framework, ClassLoader loader) {
        try {
            Class<?> knit = Class.forName("com.huawei.health.knit.ui.KnitFragment", false, loader);
            Executable onCreateView = knit.getDeclaredMethod(
                    "onCreateView", LayoutInflater.class, ViewGroup.class, Bundle.class);
            framework.hook(onCreateView).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object res = chain.proceed();
                        if (res instanceof View) {
                            Object frag = chain.getThisObject();
                            Integer pageId = fragmentPageIds.get(frag);
                            String title = fragmentTitles.get(frag);
                            if (pageId != null) {
                                View root = (View) res;
                                int normalizedId = normalizePageId(pageId, title);
                                rootViewPageIds.put(root, normalizedId);
                                attachSportSubPageTrimmer(root, normalizedId);
                            }
                        }
                        return res;
                    });
        } catch (ReflectiveOperationException e) {
            LinkageDiagnostics.failure("TRIM_HOOK_FAILED_SPORT_PAGE", e);
            Log.w(DetailTrimModule.TAG, "KnitFragment hook unavailable", e);
        }
    }

    private ArrayList<Object> filterTabs(List<?> input) {
        if (input == null) return new ArrayList<>();
        StringBuilder logBuf = !loggedTabs ? new StringBuilder("Sport tabs: ") : null;
        ArrayList<Object> kept = new ArrayList<>(input.size());
        for (Object bean : input) {
            if (bean == null) continue;
            ensureBeanResolved(bean.getClass());
            Integer id = tabId(bean);
            String title = tabTitle(bean);
            if (id != null) {
                recordTabBean(bean, id);
                if (logBuf != null) {
                    logBuf.append(id).append('=').append(title).append(", ");
                }
                int normId = normalizePageId(id, title);
                if (!config.isSportTabHidden(id) && !config.isSportTabHidden(normId)) {
                    kept.add(bean);
                }
            } else {
                kept.add(bean);
            }
        }
        if (logBuf != null && !input.isEmpty()) {
            loggedTabs = true;
            DiagLogger.logAndRecord(logBuf.toString());
        }
        if (kept.isEmpty() && !input.isEmpty()) {
            kept.add(input.get(0));
        }
        return kept;
    }

    private void recordTabBean(Object bean, int id) {
        try {
            Object frag = tabFragmentMethod != null ? tabFragmentMethod.invoke(bean) : null;
            String title = tabTitle(bean);
            if (frag != null) {
                int normId = normalizePageId(id, title);
                fragmentPageIds.put(frag, normId);
                if (title != null) fragmentTitles.put(frag, title);
                View v = getFragmentView(frag);
                if (v != null && !rootViewPageIds.containsKey(v)) {
                    rootViewPageIds.put(v, normId);
                    attachSportSubPageTrimmer(v, normId);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static int normalizePageId(int rawId, String title) {
        if ("室内跑步".equals(title)) return PAGE_INDOOR_RUN;
        if ("户外跑步".equals(title)) return PAGE_OUTDOOR_RUN;
        if ("步行".equals(title)) return PAGE_WALK;
        if ("骑行".equals(title)) return PAGE_CYCLING;
        return rawId;
    }

    private void fixCurrentTab(Object entrance, List<?> visibleTabs) {
        if (entrance == null || currentTabField == null || visibleTabs.isEmpty()) return;
        try {
            int cur = currentTabField.getInt(entrance);
            for (Object bean : visibleTabs) {
                Integer id = tabId(bean);
                if (id != null && id == cur) return;
            }
            Integer first = tabId(visibleTabs.get(0));
            if (first != null) currentTabField.setInt(entrance, first);
        } catch (Throwable ignored) {
        }
    }

    private int firstVisibleTab(Object entrance) {
        if (entrance == null) return PAGE_OUTDOOR_RUN;
        try {
            if (tabsListField != null) {
                Object list = tabsListField.get(entrance);
                int found = firstVisibleFromList(list);
                if (found > 0) return found;
            }
            for (Field f : entrance.getClass().getDeclaredFields()) {
                if (List.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Object list = f.get(entrance);
                    if (list instanceof List && isTabBeanList((List<?>) list)) {
                        tabsListField = f;
                        int found = firstVisibleFromList(list);
                        if (found > 0) return found;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return PAGE_OUTDOOR_RUN;
    }

    private int firstVisibleFromList(Object listObj) {
        if (!(listObj instanceof List)) return -1;
        for (Object bean : (List<?>) listObj) {
            Integer id = tabId(bean);
            if (id != null && !config.isSportTabHidden(id)) return id;
        }
        return -1;
    }

    private void applyTopBar(View root) {
        if (!config.isEnabled()) return;
        if (config.layout("hide.sport.category_bar")) {
            hideByName(root, "track_sport_tab");
        }
        if (config.layout("hide.sport.search")) {
            hideByName(root, "sport_search_icon");
            hideByName(root, "sport_global_search_view");
        }
        if (config.layout("hide.sport.more_menu")) {
            hideByName(root, "more_and_red_point");
        }
    }

    private void attachSportSubPageTrimmer(View root, int pageId) {
        if (root.getTag(0x7F0A9902) != null) {
            applySubPage(root, pageId);
            return;
        }
        root.setTag(0x7F0A9902, pageId);
        applySubPage(root, pageId);

        View rvView = idFitnessRv != 0 ? root.findViewById(idFitnessRv) : null;
        if (rvView instanceof ViewGroup) {
            ViewGroup rv = (ViewGroup) rvView;
            rv.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    if (config.isEnabled()) {
                        trimSingleChild(rv, child, pageId);
                        applyTopCardControls(child, pageId);
                    }
                }
                @Override
                public void onChildViewRemoved(View parent, View child) {}
            });
        }

        ViewTreeObserver vto = root.getViewTreeObserver();
        if (vto != null && vto.isAlive()) {
            vto.addOnGlobalLayoutListener(() -> {
                if (config.isEnabled()) {
                    applySubPage(root, pageId);
                }
            });
        }
    }

    private void applySubPage(View root, int pageId) {
        if (!config.isEnabled()) return;
        applyTopCardControls(root, pageId);
        View rvView = idFitnessRv != 0 ? root.findViewById(idFitnessRv) : null;
        if (rvView instanceof ViewGroup) {
            trimSportRecyclerView((ViewGroup) rvView, pageId);
        } else if (shouldHideBanner(pageId) && idBannerRoot != 0) {
            View b = root.findViewById(idBannerRoot);
            if (b != null) collapseRow(b);
        }
    }

    private void applyTopCardControls(View root, int pageId) {
        boolean isOutdoor = pageId == PAGE_OUTDOOR_RUN;
        boolean isIndoor = pageId == PAGE_INDOOR_RUN;
        boolean isWalk = pageId == PAGE_WALK;
        boolean isCycling = pageId == PAGE_CYCLING;
        boolean isRope = pageId == PAGE_ROPE;

        if (isOutdoor || isIndoor || isWalk || isCycling || isRope) {
            if (config.sportItem(pageId + "/fixed/hide.sport.run.summary",
                    isOutdoor ? "hide.sport.run.summary" : null, false)) {
                if (idNormalView != 0) hideView(root.findViewById(idNormalView));
            }
            if (config.sportItem(pageId + "/fixed/hide.sport.run.warmup",
                    isOutdoor ? "hide.sport.run.warmup" : null, false)) {
                hideByName(root, "section_img_sport_entrance_warmup");
            }
            if (config.sportItem(pageId + "/fixed/hide.sport.run.begin",
                    isOutdoor ? "hide.sport.run.begin" : null, false)) {
                hideByName(root, "section_img_sport_entrance_begin");
            }
            if (config.sportItem(pageId + "/fixed/goal")) {
                hideByName(root, "goal_card_button");
            }
            if ((isOutdoor || isCycling) && config.sportItem(pageId + "/fixed/hide.sport.run.route",
                    isOutdoor ? "hide.sport.run.route" : null, false)) {
                hideByName(root, "right_top_layout");
            }
            if (isOutdoor && config.sportItem("258/fixed/hide.sport.run.music",
                    "hide.sport.run.music", false)) {
                hideByName(root, "section_img_sport_entrance_music");
            }
        }
        if (pageId == PAGE_FITNESS) {
            if (config.sportItem("10001/fixed/hide.sport.fitness.summary", "hide.sport.fitness.summary", false)) {
                hideByName(root, "normal_view_fitness");
            }
            if (config.sportItem("10001/fixed/all_courses")) {
                hideByName(root, "common_card_button_fitness");
            }
            if (config.sportItem("10001/fixed/choose_course")) {
                hideByName(root, "no_data_button");
            }
        } else if (pageId == PAGE_YOGA) {
            if (config.sportItem("137/fixed/choose_course")) {
                hideByName(root, "no_data_button");
            }
        } else if (pageId == PAGE_GOLF) {
            if (config.sportItem("286/fixed/course_map")) {
                hideByName(root, "right_top_button");
            }
        } else if (pageId == PAGE_PLAN) {
            if (config.sportItem("2/fixed/hide.sport.plan.cards", "hide.sport.plan.cards", false)) {
                hideByName(root, "plan_resource_slot");
            } else {
                View slot = findByName(root, "plan_resource_slot");
                if (slot != null) applyPlanSubCards(slot);
            }
        }
    }

    private void applyPlanSubCards(View slot) {
        boolean hideWeight = config.sportItem("2/fixed/hide.sport.plan.weight", "hide.sport.plan.weight", false);
        boolean hideTraining = config.sportItem("2/fixed/hide.sport.plan.training", "hide.sport.plan.training", false);
        if (!hideWeight && !hideTraining) return;
        int titleId = resolveId("item_two_landscape_title");
        int cardId = resolveId("item_two_landscape_layout");
        if (titleId == 0 || cardId == 0) return;
        walkPlanCards(slot, titleId, cardId, hideWeight, hideTraining);
    }

    private void walkPlanCards(View view, int titleId, int cardId, boolean hideWeight, boolean hideTraining) {
        if (view.getId() == cardId) {
            View tv = view.findViewById(titleId);
            if (tv instanceof TextView) {
                CharSequence cs = ((TextView) tv).getText();
                String t = cs != null ? cs.toString().trim() : "";
                if (("智能体重管理".equals(t) && hideWeight) || ("智能训练计划".equals(t) && hideTraining)) {
                    hideView(view);
                }
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                walkPlanCards(vg.getChildAt(i), titleId, cardId, hideWeight, hideTraining);
            }
        }
    }

    private void trimSingleChild(ViewGroup rv, View child, int pageId) {
        if ((idNormalView != 0 && child.findViewById(idNormalView) != null)
                || (idSection45 != 0 && child.findViewById(idSection45) != null)) {
            return;
        }
        if (shouldHideBanner(pageId) && hasBanner(child)) {
            collapseRow(child);
            return;
        }
        String tailAnchor = tailCutoffAnchor(pageId);
        if (tailAnchor != null) {
            int adapterPos = adapterPosition(rv, child);
            Integer knownCutoff = rvCutoffPos.get(rv);
            if (knownCutoff != null && adapterPos >= 0 && adapterPos >= knownCutoff) {
                collapseRow(child);
                return;
            }
            String title = findSectionTitle(child);
            if (title != null && matchesTailAnchor(title, tailAnchor)) {
                if (adapterPos >= 0 && (knownCutoff == null || adapterPos < knownCutoff)) {
                    rvCutoffPos.put(rv, adapterPos);
                }
                collapseRow(child);
                return;
            }
        }
        if (idQuickEntryRoot != 0 && child.findViewById(idQuickEntryRoot) != null) {
            if (trimQuickEntriesRow(child, pageId)) collapseRow(child);
            return;
        }
        String sectionTitle = findSectionTitle(child);
        if (sectionTitle != null && shouldHideSection(pageId, sectionTitle)) {
            collapseRow(child);
        }
    }

    private void trimSportRecyclerView(ViewGroup rv, int pageId) {
        boolean hideBanner = shouldHideBanner(pageId);
        String tailAnchor = tailCutoffAnchor(pageId);
        Integer knownCutoff = rvCutoffPos.get(rv);
        boolean seenTailInChildren = false;

        int count = rv.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = rv.getChildAt(i);
            if (child.getVisibility() == View.GONE && child.getLayoutParams() != null
                    && child.getLayoutParams().height == 0) {
                if (tailAnchor != null) {
                    int pos = adapterPosition(rv, child);
                    if (knownCutoff != null && pos >= 0 && pos >= knownCutoff) {
                        seenTailInChildren = true;
                    }
                }
                continue;
            }

            if ((idNormalView != 0 && child.findViewById(idNormalView) != null)
                    || (idSection45 != 0 && child.findViewById(idSection45) != null)) {
                continue;
            }

            if (hideBanner && hasBanner(child)) {
                collapseRow(child);
                continue;
            }

            if (tailAnchor != null) {
                int adapterPos = adapterPosition(rv, child);
                if ((knownCutoff != null && adapterPos >= 0 && adapterPos >= knownCutoff)
                        || seenTailInChildren) {
                    collapseRow(child);
                    continue;
                }
                String title = findSectionTitle(child);
                if (title != null && matchesTailAnchor(title, tailAnchor)) {
                    seenTailInChildren = true;
                    if (adapterPos >= 0 && (knownCutoff == null || adapterPos < knownCutoff)) {
                        knownCutoff = adapterPos;
                        rvCutoffPos.put(rv, knownCutoff);
                    }
                    collapseRow(child);
                    continue;
                }
            }

            if (idQuickEntryRoot != 0 && child.findViewById(idQuickEntryRoot) != null) {
                if (trimQuickEntriesRow(child, pageId)) collapseRow(child);
                continue;
            }

            String sectionTitle = findSectionTitle(child);
            if (sectionTitle != null && shouldHideSection(pageId, sectionTitle)) {
                collapseRow(child);
                continue;
            }

            if (isEmptyMarketingGrid(child)) {
                collapseRow(child);
            }
        }
    }

    private boolean hasBanner(View child) {
        return (idBannerRoot != 0 && child.findViewById(idBannerRoot) != null)
                || (idBannerPager != 0 && child.findViewById(idBannerPager) != null)
                || (idBannerCantLoop != 0 && child.findViewById(idBannerCantLoop) != null)
                || (idBannerGeneric != 0 && child.findViewById(idBannerGeneric) != null)
                || (idBannerGenericCantLoop != 0 && child.findViewById(idBannerGenericCantLoop) != null);
    }

    private boolean shouldHideBanner(int pageId) {
        switch (pageId) {
            case PAGE_OUTDOOR_RUN:
                return config.sportItem("258/fixed/hide.sport.banner", null, true);
            case PAGE_INDOOR_RUN:
                return config.sportItem("264/fixed/hide.sport.banner", null, true);
            case PAGE_WALK:
                return config.sportItem("257/fixed/hide.sport.banner", null, true);
            case PAGE_RECOMMEND:
                return config.sportItem("500001/fixed/hide.sport.banner", "hide.sport.banner", false);
            case PAGE_FITNESS:
                return config.sportItem("10001/fixed/hide.sport.banner", "hide.sport.banner", false);
            default:
                return false;
        }
    }

    private String tailCutoffAnchor(int pageId) {
        switch (pageId) {
            case PAGE_OUTDOOR_RUN:
                return config.sportItem("258/fixed/tail.hot_plans", null, true) ? "热门跑步计划" : null;
            case PAGE_INDOOR_RUN:
                return config.sportItem("264/fixed/tail.indoor_training", null, true) ? "跑者室内训练" : null;
            case PAGE_WALK:
                return config.sportItem("257/fixed/tail.recommended", null, true) ? "推荐好课" : null;
            case PAGE_CYCLING:
                return config.sportItem("259/fixed/tail.cycling_essentials", null, true) ? "骑行必备" : null;
            default:
                return null;
        }
    }

    private static boolean matchesTailAnchor(String title, String anchor) {
        String clean = title.trim();
        return clean.equals(anchor) || clean.contains(anchor);
    }

    private boolean shouldHideSection(int pageId, String rawTitle) {
        String title = rawTitle.trim();
        String suffix = SECTION_TITLES.get(title);
        if (suffix == null) return false;
        String legacyKey = suffix.startsWith("hide.sport.") ? suffix : null;
        boolean defaultHidden = DEFAULT_HIDDEN_SECTIONS.contains(suffix);
        return config.sportItem(pageId + "/fixed/" + suffix, legacyKey, defaultHidden);
    }

    private boolean trimQuickEntriesRow(View row, int pageId) {
        String legacyGroup = pageId == PAGE_RECOMMEND ? "hide.sport.quick_entries" : null;
        if (config.sportItem(pageId + "/fixed/hide.sport.quick_entries", legacyGroup, false)) {
            return true;
        }
        if (idQuickEntryRoot == 0 || idQuickEntryTitle == 0) return false;
        int[] stats = new int[2];
        trimQuickEntriesWalk(row, pageId, stats);
        return stats[0] > 0 && stats[0] == stats[1];
    }

    private void trimQuickEntriesWalk(View view, int pageId, int[] stats) {
        if (view.getId() == idQuickEntryRoot) {
            stats[0]++;
            View tv = view.findViewById(idQuickEntryTitle);
            if (tv instanceof TextView) {
                CharSequence cs = ((TextView) tv).getText();
                String title = cs != null ? cs.toString().trim() : "";
                String suffix = QUICK_ENTRY_TITLES.get(title);
                if (suffix != null) {
                    String legacyKey = suffix.startsWith("hide.sport.") ? suffix : null;
                    if (config.sportItem(pageId + "/fixed/" + suffix, legacyKey, false)) {
                        hideView(view);
                        stats[1]++;
                    }
                }
            }
            return;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                trimQuickEntriesWalk(vg.getChildAt(i), pageId, stats);
            }
        }
    }

    private boolean isEmptyMarketingGrid(View child) {
        if (idMarketingGrid == 0) return false;
        if (child.getId() != idMarketingGrid && child.findViewById(idMarketingGrid) == null) return false;
        return !hasVisibleText(child);
    }

    private static boolean hasVisibleText(View v) {
        if (v.getVisibility() != View.VISIBLE) return false;
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            if (t != null && t.length() > 0 && !t.toString().trim().isEmpty()) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (hasVisibleText(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private String findSectionTitle(View root) {
        String s = readTextById(root, idHeaderTitle);
        if (s != null) return s;
        s = readTextById(root, idSubHeaderTitle);
        if (s != null) return s;
        return readTextById(root, idItemTitle);
    }

    private static String readTextById(View root, int viewId) {
        if (viewId == 0) return null;
        View v = root.findViewById(viewId);
        if (v instanceof TextView) {
            CharSequence cs = ((TextView) v).getText();
            if (cs != null && cs.length() > 0) {
                String s = cs.toString().trim();
                if (!s.isEmpty()) return s;
            }
        }
        return null;
    }

    private int adapterPosition(ViewGroup rv, View child) {
        if (rvGetChildAdapterPos == null) return -1;
        try {
            Object res = rvGetChildAdapterPos.invoke(rv, child);
            return res instanceof Integer ? (Integer) res : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static void collapseRow(View view) {
        if (view == null) return;
        boolean lpDirty = false;
        if (view.getVisibility() != View.GONE) {
            view.setVisibility(View.GONE);
        }
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null) {
            if (lp.height != 0) {
                lp.height = 0;
                lpDirty = true;
            }
            if (lp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                if (mlp.topMargin != 0 || mlp.bottomMargin != 0) {
                    mlp.topMargin = 0;
                    mlp.bottomMargin = 0;
                    lpDirty = true;
                }
            }
            if (lpDirty) {
                view.setLayoutParams(lp);
            }
        }
        if (view.getPaddingTop() != 0 || view.getPaddingBottom() != 0) {
            view.setPadding(view.getPaddingLeft(), 0, view.getPaddingRight(), 0);
        }
    }

    private static void hideView(View v) {
        if (v != null && v.getVisibility() != View.GONE) {
            v.setVisibility(View.GONE);
        }
    }

    private void hideByName(View root, String name) {
        hideView(findByName(root, name));
    }

    private View findByName(View root, String name) {
        int id = resolveId(name);
        return id == 0 ? null : root.findViewById(id);
    }

    private int resolveId(String name) {
        Integer cached = idCache.get(name);
        if (cached != null) return cached;
        int id = config.app().getResources().getIdentifier(name, "id", DetailTrimModule.HOST);
        idCache.put(name, id);
        return id;
    }

    private Integer tabId(Object bean) {
        if (bean == null) return null;
        ensureBeanResolved(bean.getClass());
        if (tabIdMethod == null) return null;
        try {
            Object res = tabIdMethod.invoke(bean);
            return res instanceof Integer ? (Integer) res : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String tabTitle(Object bean) {
        if (bean == null) return null;
        ensureBeanResolved(bean.getClass());
        try {
            if (tabTitleField != null) {
                Object res = tabTitleField.get(bean);
                return res instanceof String ? (String) res : null;
            }
            if (tabTitleMethod != null) {
                Object res = tabTitleMethod.invoke(bean);
                return res instanceof String ? (String) res : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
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
