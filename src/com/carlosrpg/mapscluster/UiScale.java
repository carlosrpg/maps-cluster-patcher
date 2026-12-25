package com.carlosrpg.mapscluster;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

/**
 * The size Maps is drawn at on the centre display, picked in QuickSettings, to be read and touched while driving: its
 * screens are given a display of that density. Under 600 dp across Maps uses its phone layout, whose panels take the
 * whole width. The instrument cluster keeps its own density, which ClusterLayout is measured for.
 */
public final class UiScale {
    private static final String TAG = "UiScale";

    /** The density until QuickSettings says otherwise: big, 480 dp across the car's 1080 px. */
    private static final int DEFAULT_DPI = 360;
    private static final int LEAST_DPI = 120, MOST_DPI = 640;
    /** Sent by QuickSettings (package-targeted) when its driver picks another size, with the extra "dpi". */
    private static final String ACTION_DPI = "com.carlosrpg.UI_DPI";
    private static final Uri QUICK_SETTINGS = Uri.parse("content://com.carlosrpg.cherry.quicksettings.voice");

    /** 0 until asked for. */
    private static int dpi;

    /** The density picked in QuickSettings, asked once per start. */
    private static int dpi(Context context) {
        if (dpi == 0) {
            int picked = 0;
            try {
                Bundle b = context.getContentResolver().call(QUICK_SETTINGS, "ui_dpi", null, null);
                if (b != null) picked = b.getInt("dpi");
            } catch (Throwable t) {
                Log.i(TAG, "QuickSettings gave no size: " + t);
            }
            dpi = usable(picked) ? picked : DEFAULT_DPI;
            Log.i(TAG, "centre display at " + dpi + " dpi");
        }
        return dpi;
    }

    private static boolean usable(int dpi) { return dpi >= LEAST_DPI && dpi <= MOST_DPI; }

    /** Draws the centre windows anew when another size is picked, or the display turns: scaled() fixes a window's size in dp. */
    static void listen(final Application application) {
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                int picked = intent.getIntExtra("dpi", 0);
                if (!usable(picked) || picked == dpi) return;
                Log.i(TAG, "QuickSettings: " + picked + " dpi");
                dpi = picked;
                ClusterLayout.recreateCentre();
            }
        };
        IntentFilter f = new IntentFilter(ACTION_DPI);
        // exported: QuickSettings is another app (the flag is required from Android 13 for this targetSdk)
        if (Build.VERSION.SDK_INT >= 33) application.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        else application.registerReceiver(r, f);
        application.registerComponentCallbacks(new ComponentCallbacks() {
            private int orientation = application.getResources().getConfiguration().orientation;
            @Override public void onConfigurationChanged(Configuration now) {
                if (now.orientation == orientation) return;
                orientation = now.orientation;
                ClusterLayout.recreateCentre();
            }
            @Override public void onLowMemory() {}
        });
    }

    /** Called first thing in the screens' attachBaseContext (tools/ui_scale.py), whose context this replaces. */
    public static Context scaled(Context base) {
        try {
            Display d = ((WindowManager) base.getSystemService(Context.WINDOW_SERVICE)).getDefaultDisplay();
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) return base;
            Configuration now = base.getResources().getConfiguration();
            int dpi = dpi(base);
            float bigger = (float) dpi / now.densityDpi;
            // Only what the density changes: the rest (night mode, language, ...) keeps following the car.
            Configuration c = new Configuration();
            c.densityDpi = dpi;
            c.screenWidthDp = Math.round(now.screenWidthDp / bigger);
            c.screenHeightDp = Math.round(now.screenHeightDp / bigger);
            c.smallestScreenWidthDp = Math.round(now.smallestScreenWidthDp / bigger);
            return base.createConfigurationContext(c);
        } catch (Throwable t) {
            Log.w(TAG, "left at the display's own size", t);
            return base;
        }
    }
}
