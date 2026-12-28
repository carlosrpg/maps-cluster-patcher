package com.carlosrpg.mapscluster;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Google Maps on the instrument cluster. When a Maps window is on a landscape display other than the default one
 * (the cluster), only a central ellipse of it is visible; there the turn card is narrowed and moved to the ellipse's
 * north-west, the trip summary becomes a box at the bottom centre, the car marker sits just above it with the
 * speedometer (and its speed-limit sign) beside it, and everything else over the map is hidden: buttons, and without
 * a route Maps' whole home screen. Back on the centre display everything is restored.
 *
 * Maps can show on both displays at once: its own window on the centre one and ClusterMapsActivity on the cluster.
 *
 * Maps' views are found by resource-id name, which survives its obfuscation. Positions are fractions of the cluster
 * window, matched to the car's 1920x720 cluster and to the patched Waze's layout there.
 */
public final class ClusterLayout implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "MapsCluster";
    private static final String MAIN_ACTIVITY = "com.google.android.maps.MapsActivity";

    // turn card: its centre x and top, the widest it shows (px) and its scale (the cluster is 107 dpi: Maps draws small)
    private static final float navX = 583f / 1920f, navTop = 0.3f, navMaxWidth = 450f, navScale = 1.5f;
    // trip summary (time left, distance, arrival): a box this wide at the bottom centre, this far from the bottom edge
    private static final float etaWidth = 560f, etaScale = 1.3f, etaBottom = 50f;
    // a prompt in the trip summary (faster route, "still there?", ...) makes it tall enough to cover the car: the
    // box then moves to the right of the car, centred where the patched Waze shows its alert, and is this wide
    private static final float alertX = 0.76f, alertY = 0.37f, alertWidth = 420f;
    /** Prompts Maps builds inside the trip summary. */
    private static final String[] PROMPTS = {"navigation_prompt", "alert_prompt_titles", "navigation_prompt_confirmation"};
    // the car marker (the camera's target) in the window, as fractions from the top-left corner
    private static final float carX = 0.5f, carY = 0.696f;
    // speedometer and speed-limit sign: their left edge and centre height, beside the car marker
    private static final float speedX = 0.55f, speedScale = 2.2f;
    /** Buttons and panels over the map that nobody can touch on the cluster. */
    private static final String[] HIDDEN = {
        "nav_search_fab_button", "nav_overview_fab", "qu_mylocation_container", "compass_container",
        "nav_sheet_content",   // the menu under the trip summary
        // Maps' home screen: search bar, category chips, explore sheet, bottom tabs, layer and directions buttons
        "search_omnibox_container", "below_search_omnibox_container", "home_bottom_sheet_container", "footer_container",
        "map_controls_container", "sidequest_container", "header_container",
    };
    /** Holds the trip summary during a route, and the explore and directions sheets otherwise: hidden without a route. */
    private static final String SHEETS = "custom_slider_container";
    /** Maps moves and resizes its panels without a layout pass (sheet slides, speed updates): re-applied this often. */
    private static final long REAPPLY_MS = 1000;

    /** True while a Maps window is on the cluster. */
    private static volatile boolean clusterActive;
    private static View clusterRoot;

    static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Called first thing in Application.onCreate (tools/hook_oncreate.py). */
    public static void install(Application application) {
        NavTheme.app = application;
        try {
            application.registerActivityLifecycleCallbacks(new ClusterLayout());
            listenForQuickSettings(application);
            UiScale.listen(application);
            Log.i(TAG, "installed");
        } catch (Throwable t) {
            Log.w(TAG, "install failed", t);
        }
    }

    // ---- two windows: Maps' own on the centre display, ClusterMapsActivity (the map) on the cluster ---------------
    // ClusterMapsActivity (tools/cluster_activity.py) runs on the cluster as a document task of its own: Maps' own
    // window, wherever it was started from, stays on the centre display. Maps opens it itself as its own window is
    // created, and QuickSettings may start it too (the same task comes forward). It has to exist before a route
    // starts: both windows follow a route as it starts, and a window created later does not join it. So it is opened
    // at once, kept while a route runs, and closed with Maps' own window.

    static final String CLUSTER_ACTIVITY = "com.carlosrpg.mapscluster.ClusterMapsActivity";
    /** Sent by QuickSettings (package-targeted) to close Maps' window on the cluster: its bring-back. */
    static final String ACTION_CLOSE_CLUSTER = "com.carlosrpg.mapscluster.CLOSE_CLUSTER_WINDOW";
    /** Every live Maps main window (MapsActivity or its cluster subclass). */
    private static final List<WeakReference<Activity>> WINDOWS = new ArrayList<>();

    private static boolean isMain(Activity a) {
        for (Class<?> c = a.getClass(); c != null; c = c.getSuperclass()) if (MAIN_ACTIVITY.equals(c.getName())) return true;
        return false;
    }

    private static boolean isClusterWindow(Activity a) { return CLUSTER_ACTIVITY.equals(a.getClass().getName()); }

    /** QuickSettings asked for the cluster window to close: Maps does not reopen it by itself until its own window
     *  is created again or something else opens it. */
    private static boolean closedOnRequest;
    private static final long WATCH_MS = 1000;
    /** How many checks in a row found the cluster window without a Maps window on the centre display. */
    private static int orphanChecks;

    /**
     * Runs from a cluster window's creation to its end, whatever it shows: it lives only beside Maps' own window.
     * That one may have been closed, or have died with the process, after which Android brings back only the windows
     * that were in sight, the cluster's among them. It may also just be re-created: three checks.
     */
    private static final Runnable WATCH = new Runnable() {
        @Override public void run() {
            List<Activity> cluster = windows(true);
            if (cluster.isEmpty()) return;
            orphanChecks = windows(false).isEmpty() ? orphanChecks + 1 : 0;
            if (orphanChecks >= 3) {
                Log.i(TAG, "no Maps window on the centre display: closing the cluster window");
                for (Activity w : cluster) w.finishAndRemoveTask();
                return;
            }
            MAIN.postDelayed(this, WATCH_MS);
        }
    };

    @Override public void onActivityCreated(Activity a, Bundle b) {
        if (isClusterWindow(a)) {
            for (Activity w : windows(true)) w.finish();   // a new cluster window replaces an older one
            closedOnRequest = false;
        }
        if (isMain(a)) WINDOWS.add(new WeakReference<>(a));
        if (isClusterWindow(a)) {
            orphanChecks = 0;
            MAIN.removeCallbacks(WATCH);
            MAIN.postDelayed(WATCH, WATCH_MS);
        }
        attach(a);
        if (isMain(a) && !isClusterWindow(a)) { closedOnRequest = false; openClusterWindow(a); }
    }
    @Override public void onActivityResumed(Activity a) {
        attach(a);
        Updater.onResume(a);
        if (isMain(a) && !isClusterWindow(a) && !closedOnRequest) openClusterWindow(a);
    }

    /** Opens the cluster window from Maps' own window [centre], when the car has a cluster display and no cluster
     *  window is there yet. The cluster is display 2, else another 1920x720 one, as QuickSettings picks it. */
    private static void openClusterWindow(Activity centre) {
        try {
            if (displayId(centre) != Display.DEFAULT_DISPLAY || !windows(true).isEmpty()) return;
            long now = SystemClock.uptimeMillis();
            if (now - openedAt < 3000) return;   // one is starting: creation and the first resume both ask
            openedAt = now;
            Display cluster = null;
            for (Display d : ((DisplayManager) centre.getSystemService(Context.DISPLAY_SERVICE)).getDisplays()) {
                if (d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
                if (d.getDisplayId() == CLUSTER_DISPLAY_ID) { cluster = d; break; }
                if (cluster == null && d.getMode().getPhysicalWidth() == 1920 && d.getMode().getPhysicalHeight() == 720) cluster = d;
            }
            if (cluster == null) return;
            ActivityOptions options = ActivityOptions.makeBasic();
            options.setLaunchDisplayId(cluster.getDisplayId());
            centre.startActivity(new Intent().setClassName(centre, CLUSTER_ACTIVITY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT), options.toBundle());
            Log.i(TAG, "cluster window opened on display " + cluster.getDisplayId());
        } catch (Throwable t) {
            Log.w(TAG, "the cluster window did not open", t);
        }
    }

    private static final int CLUSTER_DISPLAY_ID = 2;
    private static long openedAt = -3000;

    private static int displayId(Activity a) {
        try {
            return a.getWindowManager().getDefaultDisplay().getDisplayId();
        } catch (Throwable t) {
            return Display.DEFAULT_DISPLAY;
        }
    }

    /** Whether Maps' own window shows a route: its turn card is up. */
    private static boolean routeRunning() {
        for (Activity w : windows(false)) {
            View card = byName(w.getWindow().getDecorView(), "trip_pager_container");
            if (card != null && card.isShown()) return true;
        }
        return false;
    }
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {
        for (Iterator<WeakReference<Activity>> it = WINDOWS.iterator(); it.hasNext(); ) {
            Activity w = it.next().get();
            if (w == null || w == a) it.remove();
        }
    }

    /** Live, not finishing cluster windows (true) or Maps' own windows (false). */
    private static List<Activity> windows(boolean cluster) {
        List<Activity> out = new ArrayList<>();
        for (WeakReference<Activity> ref : WINDOWS) {
            Activity w = ref.get();
            if (w != null && !w.isFinishing() && !w.isDestroyed() && isClusterWindow(w) == cluster) out.add(w);
        }
        return out;
    }

    /** Draws Maps' own windows anew, at the size UiScale now gives. */
    static void recreateCentre() {
        for (Activity w : windows(false)) w.recreate();
    }

    private static void listenForQuickSettings(Application application) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (routeRunning()) {   // reopened, it would not show the route
                    Log.i(TAG, "QuickSettings: close the cluster window: kept, a route is running");
                    return;
                }
                Log.i(TAG, "QuickSettings: close the cluster window");
                closedOnRequest = true;
                for (Activity w : windows(true)) w.finish();
            }
        };
        IntentFilter f = new IntentFilter(ACTION_CLOSE_CLUSTER);
        // exported: QuickSettings is another app (the flag is required from Android 13 for this targetSdk)
        if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        else application.registerReceiver(r, f);
    }

    // A tag key needs a resource-id-shaped int; these are in the app package range and unused by Maps.
    private static final int R_LISTENER = 0x7f5a7e01, R_ON_CLUSTER = 0x7f5a7e02, R_WIDTH = 0x7f5a7e03, R_VISIBILITY = 0x7f5a7e04;

    /** One layout listener per window; it re-checks the display on every pass, so a move between displays is seen. */
    private static void attach(Activity a) {
        try {
            final View root = a.getWindow().getDecorView();
            if (root.getTag(R_LISTENER) != null) return;
            ViewTreeObserver.OnGlobalLayoutListener l = new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() { apply(root); }
            };
            root.setTag(R_LISTENER, l);
            root.getViewTreeObserver().addOnGlobalLayoutListener(l);
        } catch (Throwable t) {
            Log.w(TAG, "attach failed", t);
        }
    }

    private static boolean onCluster(View root) {
        Display d = root.getDisplay();
        return d != null && d.getDisplayId() != Display.DEFAULT_DISPLAY && root.getWidth() > root.getHeight();
    }

    private static void apply(View root) {
        try {
            boolean cluster = onCluster(root);
            boolean was = Boolean.TRUE.equals(root.getTag(R_ON_CLUSTER));
            if (!cluster && !was) return;
            root.setTag(R_ON_CLUSTER, cluster);
            if (cluster != was) Log.i(TAG, cluster ? "window on the cluster" : "window back on the centre display");
            View nav = byName(root, "trip_pager_container"), eta = byName(root, "nav_sheet"), header = byName(root, "header");
            View limit = byName(root, "speed_limit");
            View speed = limit != null && limit.getParent() instanceof View ? (View) limit.getParent() : byName(root, "speedometer");
            for (String name : HIDDEN) hide(byName(root, name), cluster);
            hide(buttonColumn(root), cluster);
            hide(byName(root, SHEETS), cluster && !(nav != null && nav.isShown()));   // no route: only the map
            if (cluster) clusterMap = mapSurface(root);
            int w = root.getWidth(), h = root.getHeight();
            if (cluster) {
                if (clusterRoot != root) { clusterRoot = root; RENDERS_CLUSTER.clear(); clusterActive = true; MAIN.postDelayed(REAPPLY, REAPPLY_MS); }
                if (nav != null) { width(nav, (int) (navMaxWidth / navScale)); place(nav, navScale, navX * w, navTop * h, 0.5f, 0f); }
                if (eta != null && header != null && header.getHeight() > 0) {
                    if (promptIn(root, eta, header)) {
                        width(eta, (int) (alertWidth / etaScale));
                        // its centre on the alert's, never past the window's right edge
                        float x = Math.min(alertX * w, w - etaBottom - alertWidth / 2f);
                        place(eta, etaScale, x, alertY * h - etaScale * header.getHeight() / 2f, 0.5f, 0f);
                    } else {
                        width(eta, (int) (etaWidth / etaScale));
                        place(eta, etaScale, 0.5f * w, h - etaBottom - etaScale * header.getHeight(), 0.5f, 0f);
                    }
                    // the sheet goes on below its header (where the menu was): raised off the bottom edge, only the box shows
                    eta.setClipBounds(new Rect(0, 0, eta.getWidth(), header.getHeight()));
                }
                if (speed != null) { unclip(root, speed); place(speed, speedScale, speedX * w, carY * h, 0f, 0.5f); }
            } else {
                for (View v : new View[] {nav, eta, speed}) restore(v);
                if (eta != null) eta.setClipBounds(null);
                if (clusterRoot == root) leftCluster();
            }
        } catch (Throwable t) {
            Log.w(TAG, "apply failed", t);
        }
    }

    private static final Runnable REAPPLY = new Runnable() {
        @Override public void run() {
            View root = clusterRoot;
            if (root == null) return;
            if (!root.isAttachedToWindow()) { leftCluster(); return; }
            apply(root);
            if (clusterRoot == root) MAIN.postDelayed(this, REAPPLY_MS);
        }
    };

    // A tag key for the plain trip summary's height in this window.
    private static final int R_ETA_HEIGHT = 0x7f5a7e05;

    /** Whether the trip summary [eta] shows a prompt: one of Maps' prompt views is shown inside it, or its header is
     *  well over the height it has with the summary alone (the smallest seen in this window). */
    private static boolean promptIn(View root, View eta, View header) {
        for (String name : PROMPTS) {
            View v = byName(eta, name);
            if (v != null && v.isShown()) return true;
        }
        Object plain = root.getTag(R_ETA_HEIGHT);
        int height = header.getHeight();
        if (plain == null || height < (Integer) plain) { root.setTag(R_ETA_HEIGHT, height); return false; }
        return height > 1.5f * (Integer) plain;
    }

    /** The column of round buttons at the map's edge (search, sound, overview): the nearest LinearLayout above one. */
    private static View buttonColumn(View root) {
        View v = byName(root, "nav_search_fab_button");
        if (v == null) v = byName(root, "nav_overview_fab");
        for (ViewParent p = v == null ? null : v.getParent(); p instanceof View && p != root; p = p.getParent()) {
            if (p instanceof android.widget.LinearLayout) return (View) p;
        }
        return null;
    }

    // ---- car marker ---------------------------------------------------------------------------------------------
    // Maps' camera position carries a look-ahead: where its target (the car, while navigating) sits in the window,
    // x and y in -1..1 from the centre. tools/camera.py routes it here as every camera position is built. Maps can
    // have a window on each display, each with its own map; a map's frames are built on its own render thread, so
    // the look-ahead is replaced only on the render thread of the cluster window's map.

    private static Object clusterLookAhead;
    private static boolean lookAheadFailed;
    /** The map surface of the window on the cluster. */
    private static volatile View clusterMap;
    /** Thread -> whether it renders the cluster window's map; emptied when that window changes. */
    private static final Map<Thread, Boolean> RENDERS_CLUSTER = new ConcurrentHashMap<>();

    /** The look-ahead Maps should use: for the cluster window's map the one that puts the target at (carX, carY). */
    public static Object lookAhead(Object maps) {
        if (!clusterActive || lookAheadFailed || maps == null) return maps;
        try {
            Thread thread = Thread.currentThread();
            Boolean mine = RENDERS_CLUSTER.get(thread);
            if (mine == null) {
                View map = clusterMap;
                if (map == null) return maps;
                mine = sharesField(thread, map);
                RENDERS_CLUSTER.put(thread, mine);
                if (mine) Log.i(TAG, "the cluster map is rendered by " + thread.getName() + " #" + thread.getId());
            }
            if (!mine) return maps;
            if (clusterLookAhead == null) {
                clusterLookAhead = maps.getClass().getConstructor(float.class, float.class).newInstance(2f * carX - 1f, 2f * carY - 1f);
                Log.i(TAG, "look-ahead on the cluster: " + clusterLookAhead + " (Maps' own: " + maps + ")");
            }
            return clusterLookAhead;
        } catch (Throwable t) {
            lookAheadFailed = true;
            Log.w(TAG, "look-ahead failed; the car keeps Maps' position", t);
            return maps;
        }
    }

    /** Maps' render thread and the surface it draws hold the same renderer object: whether [thread] and [surface]
     *  share one in their own fields. */
    private static boolean sharesField(Thread thread, View surface) throws IllegalAccessException {
        if (thread.getClass() == Thread.class) return false;
        for (Field f : thread.getClass().getDeclaredFields()) {
            if (f.getType().isPrimitive() || Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            Object held = f.get(thread);
            if (held == null) continue;
            for (Field g : surface.getClass().getDeclaredFields()) {
                if (g.getType().isPrimitive() || Modifier.isStatic(g.getModifiers())) continue;
                g.setAccessible(true);
                if (g.get(surface) == held) return true;
            }
        }
        return false;
    }

    /** The surface Maps draws the window's map on: the SurfaceView inside its map frame. */
    private static View mapSurface(View root) {
        View frame = byName(root, "map_frame");
        if (!(frame instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) frame;
        for (int i = 0; i < g.getChildCount(); i++) if (g.getChildAt(i) instanceof SurfaceView) return g.getChildAt(i);
        return null;
    }

    private static void leftCluster() {
        clusterRoot = null;
        clusterActive = false;
        clusterMap = null;
        RENDERS_CLUSTER.clear();
    }

    private static View byName(View root, String idName) {
        int id = root.getResources().getIdentifier(idName, "id", root.getContext().getPackageName());
        return id == 0 ? null : root.findViewById(id);
    }

    /** Hides [v] on the cluster and gives it its own visibility back elsewhere. */
    private static void hide(View v, boolean hidden) {
        if (v == null) return;
        if (hidden) {
            if (v.getVisibility() == View.GONE) return;
            if (v.getTag(R_VISIBILITY) == null) v.setTag(R_VISIBILITY, v.getVisibility());
            v.setVisibility(View.GONE);
        } else if (v.getTag(R_VISIBILITY) != null) {
            v.setVisibility((Integer) v.getTag(R_VISIBILITY));
            v.setTag(R_VISIBILITY, null);
        }
    }

    /** Lays [v] out [px] wide (Maps' own width is kept for the way back). */
    private static void width(View v, int px) {
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null || lp.width == px) return;
        if (v.getTag(R_WIDTH) == null) v.setTag(R_WIDTH, lp.width);
        lp.width = px;
        v.setLayoutParams(lp);
    }

    /** Scales [v] about its top-left corner and moves it so that the point (ax, ay) of the scaled view lands on
     *  the window's pixel (x, y). */
    private static void place(View v, float scale, float x, float y, float ax, float ay) {
        if (v.getWidth() == 0) return;
        v.setPivotX(0f);
        v.setPivotY(0f);
        v.setScaleX(scale);
        v.setScaleY(scale);
        int[] loc = new int[2];
        v.getLocationInWindow(loc);   // with pivot (0,0) this is the laid-out corner plus the current translation
        float tx = x - ax * scale * v.getWidth() - (loc[0] - v.getTranslationX());
        float ty = y - ay * scale * v.getHeight() - (loc[1] - v.getTranslationY());
        if (Math.abs(tx - v.getTranslationX()) > 0.5f) v.setTranslationX(tx);
        if (Math.abs(ty - v.getTranslationY()) > 0.5f) v.setTranslationY(ty);
    }

    /** A moved, enlarged view leaves its (own-sized) parents, which would clip it. */
    private static void unclip(View root, View v) {
        for (ViewParent p = v.getParent(); p instanceof ViewGroup && p != root; p = p.getParent()) {
            if (((ViewGroup) p).getClipChildren()) ((ViewGroup) p).setClipChildren(false);
        }
    }

    private static void restore(View v) {
        if (v == null) return;
        v.setScaleX(1f); v.setScaleY(1f); v.setTranslationX(0f); v.setTranslationY(0f);
        if (v.getTag(R_WIDTH) != null) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            lp.width = (Integer) v.getTag(R_WIDTH);
            v.setLayoutParams(lp);
            v.setTag(R_WIDTH, null);
        }
    }
}
