package com.carlosrpg.mapscluster;

import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

/**
 * Day or night colours during a route. Maps turns its own theme off there and picks by the sun, so a dark Maps went
 * light by day; its automatic choice now follows the theme picked in Maps' settings (tools/nav_theme.py).
 */
public final class NavTheme {
    /** Set as the app starts (ClusterLayout.install). */
    static Context app;

    /** Whether [theme], Maps' setting (ON, OFF or FOLLOW_SYSTEM), means dark now. */
    public static boolean dark(Enum<?> theme) {
        if ("ON".equals(theme.name())) return true;
        if ("OFF".equals(theme.name())) return false;
        // Asked of the service: during a route Maps forces its own configuration to day. The car's settings set yes or no.
        int mode = app.getSystemService(UiModeManager.class).getNightMode();
        if (mode == UiModeManager.MODE_NIGHT_YES) return true;
        if (mode == UiModeManager.MODE_NIGHT_NO) return false;
        // shortcut: a system on a schedule reads as day from Android 12 on, where the whole process is forced; the car has no schedule
        return (Resources.getSystem().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }
}
