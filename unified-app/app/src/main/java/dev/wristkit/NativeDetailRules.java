package dev.wristkit;

import android.app.Activity;
import android.content.res.Resources;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.webkit.WebView;
import android.widget.TextView;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import static dev.wristkit.DetailSettings.Rule.*;

final class NativeDetailRules {
    enum Page { HOME, RINGS, SLEEP, OXYGEN, TEMPERATURE }

    private static final Map<Activity, Session> SESSIONS = new WeakHashMap<>();

    private static final Map<View, Session> ACTIVE = new IdentityHashMap<>();
    private static boolean checkingText;

    static void install(XposedInterface framework) {
        try {
            Method attach = ViewGroup.class.getDeclaredMethod("attachViewToParent",
                    View.class, int.class, ViewGroup.LayoutParams.class);
            framework.hook(attach).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        Object result = chain.proceed();
                        markDirty((View) chain.getThisObject());
                        return result;
                    });
        } catch (ReflectiveOperationException e) {
            Log.w(DetailTrimModule.TAG, "Row attach hook unavailable", e);
        }
        try {
            Method setText = TextView.class.getDeclaredMethod("setText", CharSequence.class,
                    TextView.BufferType.class, boolean.class, int.class);
            framework.hook(setText).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept(chain -> {
                        if (checkingText || ACTIVE.isEmpty()
                                || Looper.myLooper() != Looper.getMainLooper()) {
                            return chain.proceed();
                        }
                        TextView view = (TextView) chain.getThisObject();
                        if (view instanceof android.widget.EditText) return chain.proceed();
                        Session session = ACTIVE.get(view.getRootView());
                        if (session == null || session.page == Page.HOME) return chain.proceed();
                        boolean relevant = isCardTitle(chain.getArg(0));
                        if (!relevant) {
                            checkingText = true;
                            try {
                                relevant = isCardTitle(view.getText());
                            } finally {
                                checkingText = false;
                            }
                        }
                        Object result = chain.proceed();
                        if (relevant) session.dirty = true;
                        return result;
                    });
        } catch (ReflectiveOperationException e) {
            Log.w(DetailTrimModule.TAG, "Card title hook unavailable", e);
        }
    }

    private static boolean isCardTitle(Object value) {
        if (!(value instanceof CharSequence)) return false;
        CharSequence text = (CharSequence) value;
        if (text.length() < 4 || text.length() > 20) return false;
        switch (text.toString().trim()) {
            case "三环挑战":
            case "动一动点亮三环":
            case "血氧小知识":
            case "今日推荐":
            case "健康研究":
            case "最新上线":
            case "个性化助眠旋律":
            case "自然声音·白噪音":
            case "舒眠音乐":
                return true;
            default:
                return false;
        }
    }

    private static void markDirty(View view) {
        if (Looper.myLooper() != Looper.getMainLooper() || ACTIVE.isEmpty()) return;
        Session session = ACTIVE.get(view.getRootView());
        if (session != null && session.page != Page.HOME) session.dirty = true;
    }

    static void settingsChanged() {
        for (Session session : ACTIVE.values()) {
            session.dirty = true;
            session.root.invalidate();
        }
    }

    static Page pageFor(String activity) {
        if (activity == null || activity.endsWith(".MainActivity")) return null;
        switch (activity) {
            case "com.huawei.ui.main.stories.fitness.activity.active.KnitActiveRecordActivity":
                return Page.RINGS;
            case "com.huawei.ui.main.stories.fitness.activity.coresleep.KnitSleepDetailActivity":
                return Page.SLEEP;
            case "com.huawei.ui.main.stories.fitness.activity.bloodoxygen.KnitBloodOxygenDetailActivity":
                return Page.OXYGEN;
            case "com.huawei.ui.main.stories.health.activity.healthdata.KnitTemperatureActivity":
                return Page.TEMPERATURE;
            default:
                if (activity.endsWith("ActiveRecordActivity")) return Page.RINGS;
                if (activity.endsWith("SleepDetailActivity")) return Page.SLEEP;
                if (activity.endsWith("BloodOxygenDetailActivity")) return Page.OXYGEN;
                if (activity.endsWith("TemperatureActivity")
                        || activity.endsWith("TemperatureDetailActivity")) {
                    return Page.TEMPERATURE;
                }
                return null;
        }
    }

    static void attach(Activity activity, Page page, DetailSettings settings) {
        Session session = SESSIONS.get(activity);
        if (session == null) {
            session = new Session(activity.getWindow().getDecorView(), page, settings);
            SESSIONS.put(activity, session);
        }
        session.attach();
    }

    static void detach(Activity activity) {
        Session session = SESSIONS.get(activity);
        if (session != null) session.detach();
    }

    static void remove(Activity activity) {
        Session session = SESSIONS.remove(activity);
        if (session != null) session.dispose();
    }

    private static final class Session implements ViewTreeObserver.OnPreDrawListener,
            ViewTreeObserver.OnGlobalLayoutListener {
        private final View root;
        private final Page page;
        private final DetailSettings settings;
        private final Map<Integer, String> ids = new HashMap<>();
        private final Map<View, HiddenView> hidden = new WeakHashMap<>();
        private final Set<DetailSettings.Rule> reported = java.util.EnumSet.noneOf(DetailSettings.Rule.class);
        private ViewTreeObserver tree;
        private final Set<View> targets = Collections.newSetFromMap(new IdentityHashMap<>());
        private final int homeButtonsId;
        private java.lang.ref.WeakReference<ViewGroup> cachedHomeButtons;
        private boolean dirty;
        private boolean waitingForLayout;

        Session(View root, Page page, DetailSettings settings) {
            this.root = root;
            this.page = page;
            this.settings = settings;
            homeButtonsId = page == Page.HOME ? root.getResources().getIdentifier(
                    "model_right_btn_area", "id", DetailTrimModule.HOST) : 0;
        }

        void attach() {
            if (tree != null && tree.isAlive()) return;
            tree = root.getViewTreeObserver();
            tree.addOnPreDrawListener(this);
            tree.addOnGlobalLayoutListener(this);
            ACTIVE.put(root, this);
            dirty = true;
        }

        void detach() {
            if (tree != null && tree.isAlive()) {
                tree.removeOnPreDrawListener(this);
                tree.removeOnGlobalLayoutListener(this);
            }
            ACTIVE.remove(root);
            tree = null;
            waitingForLayout = false;
        }

        void dispose() {
            detach();
            hidden.clear();
        }

        @Override public void onGlobalLayout() {
            dirty = true;
        }

        @Override public boolean onPreDraw() {
            if (!dirty) {
                waitingForLayout = false;
                return true;
            }
            dirty = false;
            targets.clear();
            if (page == Page.HOME) {
                ViewGroup buttons = cachedHomeButtons == null ? null : cachedHomeButtons.get();
                if (buttons == null || !buttons.isAttachedToWindow()) {
                    View area = homeButtonsId == 0 ? null : root.findViewById(homeButtonsId);
                    buttons = area instanceof ViewGroup ? (ViewGroup) area : null;
                    cachedHomeButtons = buttons == null ? null : new java.lang.ref.WeakReference<>(buttons);
                }
                if (buttons != null) {
                    for (int i = 0; i < buttons.getChildCount(); i++) {
                        add(targets, HOME_RING_BUTTONS, buttons.getChildAt(i));
                    }
                }
            } else {
                scan(root, targets);
            }

            boolean changed = false;
            Iterator<Map.Entry<View, HiddenView>> old = hidden.entrySet().iterator();
            while (old.hasNext()) {
                Map.Entry<View, HiddenView> entry = old.next();
                View view = entry.getKey();
                if (view != null && !targets.contains(view)) {
                    changed |= entry.getValue().restore(view) && view.getRootView() == root;
                    old.remove();
                }
            }
            for (View target : targets) {
                HiddenView state = hidden.get(target);
                if (state == null) {
                    state = new HiddenView(target);
                    hidden.put(target, state);
                }
                changed |= state.hide(target, isDetailListItem(target));
            }
            targets.clear();
            boolean defer = page != Page.HOME && changed && !waitingForLayout;
            waitingForLayout = defer;
            return !defer;
        }

        private boolean isDetailListItem(View view) {
            return view.getParent() instanceof View
                    && "fitness_main_rv".equals(id((View) view.getParent()));
        }

        private void scan(View view, Set<View> targets) {
            String id = id(view);
            if (page == Page.SLEEP) {
                if ("tab_card_view".equals(id)) {
                    add(targets, SLEEP_TAB, view);
                } else if (view instanceof WebView
                        && ancestor(view, "layout_webview") != null
                        && ancestor(view, "section_summary_layout") == null) {
                    add(targets, SLEEP_TYPE, listRow(view));
                }
                if ("item_application_icon_root_layout".equals(id)) {
                    add(targets, SLEEP_RESEARCH, marketingRow(view));
                }
            }
            if (page == Page.TEMPERATURE && "layout_marketing_grid".equals(id)) {
                add(targets, TEMP_RESEARCH, view);
            }
            if (page == Page.RINGS) {
                if ("item_one_grid_small_root_layout".equals(id)) {
                    add(targets, RINGS_CHALLENGE, marketingRow(view));
                } else if ("item_one_landscape_layout".equals(id)) {
                    add(targets, RINGS_MOVE, marketingRow(view));
                }
            }
            if (page == Page.OXYGEN && "item_one_landscape_layout".equals(id)) {
                add(targets, OXYGEN_KNOWLEDGE, marketingRow(view));
            }
            if (page == Page.SLEEP) {
                if ("section_three_button_view_layout".equals(id)) {
                    add(targets, SLEEP_ACTIONS, rowOrSelf(view));
                } else if ("item_quick_entry_root_layout".equals(id)) {
                    add(targets, SLEEP_AUDIO_ROW, marketingRow(view));
                } else if ("item_one_grid_small_root_layout".equals(id)
                        || "item_square_landscape_slide_root_layout".equals(id)) {
                    add(targets, SLEEP_PERSONAL_MUSIC, marketingRow(view));
                }
            }
            if (view instanceof TextView) {
                CharSequence label = ((TextView) view).getText();
                if (isCardTitle(label)) select(view, label.toString().trim(), targets);
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    scan(group.getChildAt(i), targets);
                }
            }
        }

        private void select(View view, String label, Set<View> targets) {
            switch (page) {
                case RINGS:
                    if ("三环挑战".equals(label)) add(targets, RINGS_CHALLENGE, marketingRow(view));
                    if ("动一动点亮三环".equals(label)) add(targets, RINGS_MOVE, marketingRow(view));
                    return;
                case OXYGEN:
                    if ("血氧小知识".equals(label)) add(targets, OXYGEN_KNOWLEDGE, marketingRow(view));
                    if ("健康研究".equals(label)) add(targets, OXYGEN_RESEARCH, marketingRow(view));
                    return;
                case SLEEP:
                    selectSleep(view, label, targets);
            }
        }

        private void selectSleep(View view, String label, Set<View> targets) {
            switch (label) {
                case "今日推荐":
                    add(targets, SLEEP_RECOMMENDED, listRow(ancestor(view, "series_course_layout")));
                    break;
                case "健康研究":
                    add(targets, SLEEP_RESEARCH, marketingRow(view));
                    break;
                case "最新上线":
                    add(targets, SLEEP_NEW_RELEASES, marketingRow(view));
                    break;
                case "个性化助眠旋律":
                case "自然声音·白噪音":
                case "舒眠音乐":
                    add(targets, SLEEP_PERSONAL_MUSIC, marketingRow(view));
                    break;
                default:
                    break;
            }
        }

        private View marketingRow(View view) {
            View container = ancestor(view, "layout_marketing_grid");
            return listRow(container);
        }

        private View rowOrSelf(View view) {
            View row = listRow(view);
            return row == null ? view : row;
        }

        private View listRow(View view) {
            for (View current = view; current != null && current.getParent() instanceof View; ) {
                View parent = (View) current.getParent();
                if ("fitness_main_rv".equals(id(parent))) return current;
                current = parent;
            }
            return null;
        }

        private View ancestor(View view, String wanted) {
            for (View next = view; next != null; ) {
                if (wanted.equals(id(next))) return next;
                next = next.getParent() instanceof View ? (View) next.getParent() : null;
            }
            return null;
        }

        private String id(View view) {
            int id = view.getId();
            if (id <= 0) return "";
            String name = ids.get(id);
            if (name == null) {
                try {
                    name = view.getResources().getResourceEntryName(id);
                } catch (Resources.NotFoundException ignored) {
                    name = "";
                }
                ids.put(id, name);
            }
            return name;
        }

        private void add(Set<View> targets, DetailSettings.Rule rule, View target) {
            if (target == null || !settings.hides(rule)) return;
            targets.add(target);
            if (reported.add(rule)) {
                LinkageDiagnostics.mark("TRIM_RULE_APPLIED_" + rule.name());
                DiagLogger.logAndRecord("Applied " + rule.name());
            }
        }
    }

    private static final class HiddenView {
        private int visibility;
        private ViewGroup.LayoutParams collapsedParams;
        private Integer height;
        private Integer topMargin;
        private Integer bottomMargin;

        HiddenView(View view) { visibility = view.getVisibility(); }

        boolean hide(View view, boolean listItem) {
            boolean changed = view.getVisibility() != View.GONE;
            if (changed) {
                visibility = view.getVisibility();
                view.setVisibility(View.GONE);
            }
            if (!listItem) return restoreSize(view) || changed;

            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params == null) return changed;
            if (collapsedParams != params) {
                collapsedParams = params;
                height = topMargin = bottomMargin = null;
            }
            boolean sizeChanged = params.height != 0;
            if (sizeChanged) {
                height = params.height;
                params.height = 0;
            }
            if (params instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
                if (margins.topMargin != 0) {
                    topMargin = margins.topMargin;
                    margins.topMargin = 0;
                    sizeChanged = true;
                }
                if (margins.bottomMargin != 0) {
                    bottomMargin = margins.bottomMargin;
                    margins.bottomMargin = 0;
                    sizeChanged = true;
                }
            }
            if (sizeChanged) view.requestLayout();
            return sizeChanged || changed;
        }

        private boolean restoreSize(View view) {
            ViewGroup.LayoutParams params = view.getLayoutParams();
            boolean changed = false;
            if (params != null && params == collapsedParams) {
                if (height != null && params.height == 0) {
                    params.height = height;
                    changed = true;
                }
                if (params instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams margins = (ViewGroup.MarginLayoutParams) params;
                    if (topMargin != null && margins.topMargin == 0) {
                        margins.topMargin = topMargin;
                        changed = true;
                    }
                    if (bottomMargin != null && margins.bottomMargin == 0) {
                        margins.bottomMargin = bottomMargin;
                        changed = true;
                    }
                }
            }
            collapsedParams = null;
            height = topMargin = bottomMargin = null;
            if (changed) view.requestLayout();
            return changed;
        }

        boolean restore(View view) {
            boolean changed = restoreSize(view);
            if (view.getVisibility() == View.GONE && visibility != View.GONE) {
                view.setVisibility(visibility);
                return true;
            }
            return changed;
        }
    }

    private NativeDetailRules() {}
}
