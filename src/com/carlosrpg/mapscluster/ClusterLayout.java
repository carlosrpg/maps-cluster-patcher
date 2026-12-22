package com.carlosrpg.mapscluster;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;

/**
 * Google Maps' navigation screen on the instrument cluster. When a Maps window is on a landscape display other than
 * the default one (the cluster), only a central ellipse of it is visible; there the turn card is narrowed and moved to
 * the ellipse's north-west, the trip summary becomes a box at the bottom centre, the car marker sits just above it
 * with the speedometer (and its speed-limit sign) beside it, and the buttons that would cover the map are hidden. Back on the centre
 * display everything is restored.
 *
 * Maps' views are found by resource-id name, which survives its obfuscation. Positions are fractions of the cluster
 * window, matched to the car's 1920x720 cluster and to the patched Waze's layout there.
 */
public final class ClusterLayout implements Application.ActivityLifecycleCallbacks {
    private static final String TAG = "MapsCluster";

    // turn card: its centre x and top, the widest it shows (px) and its scale (the cluster is 107 dpi: Maps draws small)
    private static final float navX = 583f / 1920f, navTop = 0.3f, navMaxWidth = 450f, navScale = 1.5f;
    // trip summary (time left, distance, arrival): a box this wide at the bottom centre, this far from the bottom edge
    private static final float etaWidth = 560f, etaScale = 1.3f, etaBottom = 8f;
    // the car marker (the camera's target) in the window, as fractions from the top-left corner
    private static final float carX = 0.5f, carY = 0.71f;
    // speedometer and speed-limit sign: their left edge and centre height, beside the car marker
    private static final float speedX = 0.55f, speedScale = 2.2f;
    /** Buttons over the map that nobody can touch on the cluster. */
    private static final String[] HIDDEN = {
        "nav_search_fab_button", "nav_overview_fab", "qu_mylocation_container", "compass_container",
        "nav_sheet_content",   // the menu under the trip summary
    };
    /** Maps moves and resizes its panels without a layout pass (sheet slides, speed updates): re-applied this often. */
    private static final long REAPPLY_MS = 1000;

    /** True while a Maps window is on the cluster. */
    private static volatile boolean clusterActive;
    private static View clusterRoot;

    static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Called first thing in Application.onCreate (tools/hook_oncreate.py). */
    public static void install(Application application) {
        try {
            application.registerActivityLifecycleCallbacks(new ClusterLayout());
            Log.i(TAG, "installed");
        } catch (Throwable t) {
            Log.w(TAG, "install failed", t);
        }
    }

    @Override public void onActivityCreated(Activity a, Bundle b) { attach(a); }
    @Override public void onActivityResumed(Activity a) { attach(a); Updater.onResume(a); }
    @Override public void onActivityStarted(Activity a) {}
    @Override public void onActivityPaused(Activity a) {}
    @Override public void onActivityStopped(Activity a) {}
    @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
    @Override public void onActivityDestroyed(Activity a) {}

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
            int w = root.getWidth(), h = root.getHeight();
            if (cluster) {
                if (clusterRoot != root) { clusterRoot = root; clusterActive = true; MAIN.postDelayed(REAPPLY, REAPPLY_MS); }
                if (nav != null) { width(nav, (int) (navMaxWidth / navScale)); place(nav, navScale, navX * w, navTop * h, 0.5f, 0f); }
                if (eta != null && header != null && header.getHeight() > 0) {
                    width(eta, (int) (etaWidth / etaScale));
                    place(eta, etaScale, 0.5f * w, h - etaBottom - etaScale * header.getHeight(), 0.5f, 0f);
                }
                if (speed != null) { unclip(root, speed); place(speed, speedScale, speedX * w, carY * h, 0f, 0.5f); }
            } else {
                for (View v : new View[] {nav, eta, speed}) restore(v);
                if (clusterRoot == root) { clusterRoot = null; clusterActive = false; }
            }
        } catch (Throwable t) {
            Log.w(TAG, "apply failed", t);
        }
    }

    private static final Runnable REAPPLY = new Runnable() {
        @Override public void run() {
            View root = clusterRoot;
            if (root == null) return;
            if (!root.isAttachedToWindow()) { clusterRoot = null; clusterActive = false; return; }
            apply(root);
            if (clusterRoot == root) MAIN.postDelayed(this, REAPPLY_MS);
        }
    };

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
    // x and y in -1..1 from the centre. tools/camera.py routes it here as every camera position is built.

    private static java.lang.reflect.Constructor<?> lookAheadNew;
    private static Object clusterLookAhead;
    private static boolean lookAheadFailed;

    /** The look-ahead Maps should use: on the cluster the one that puts the target at (carX, carY). */
    public static Object lookAhead(Object maps) {
        if (!clusterActive || lookAheadFailed || maps == null) return maps;
        try {
            if (clusterLookAhead == null) {
                lookAheadNew = maps.getClass().getConstructor(float.class, float.class);
                clusterLookAhead = lookAheadNew.newInstance(2f * carX - 1f, 2f * carY - 1f);
                Log.i(TAG, "look-ahead on the cluster: " + clusterLookAhead + " (Maps' own: " + maps + ")");
            }
            return clusterLookAhead;
        } catch (Throwable t) {
            lookAheadFailed = true;
            Log.w(TAG, "look-ahead failed; the car keeps Maps' position", t);
            return maps;
        }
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
