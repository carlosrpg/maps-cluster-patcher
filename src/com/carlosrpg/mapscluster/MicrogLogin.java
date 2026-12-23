package com.carlosrpg.mapscluster;

import android.accounts.AccountManager;
import android.accounts.AccountManagerCallback;
import android.accounts.AccountManagerFuture;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcelable;
import android.util.Log;
import android.widget.Toast;

/**
 * Maps' sign-in on microG, done the way the patched Waze does it: the Google account lives in microG, is added on
 * microG's own screen and is never added through Android.
 *
 * Maps' "sign in" and "add another account" ask Android's AccountManager to add an account. A car's user is often
 * restricted from that (no_modify_accounts): Android answers "this change isn't allowed by your administrator" and
 * nothing is added. Maps' account chooser has an "add account" activity of its own, which opens Settings' add-account
 * page: the same refusal. tools/microg.py routes all of them here instead:
 * 1. microG's account provider is asked for its accounts. Maps lists accounts through Android, where an account of
 *    microG's shows only once microG has made it visible to Maps, which is what that request makes microG do. So an
 *    account already in microG (added for another app) appears in Maps. The same is asked as Maps starts.
 * 2. With no account in microG that Maps did not already show, microG's own sign-in screen opens; it adds the account itself, which the restriction does
 *    not stop. Back in Maps the provider is asked again, so the new account appears.
 */
public final class MicrogLogin {
    private static final String TAG = "MapsMicrog";
    /** microG's (ReVanced / MicroG-RE) account type and vendor id, tools/microg.py's default. */
    private static final String VENDOR = "app.revanced";

    /** As Maps starts (ClusterLayout.install): an account already in microG shows in Maps without a tap. */
    static void atStart(final Context context) {
        new Thread(new Runnable() {
            @Override public void run() { reveal(context, VENDOR); }
        }, "maps-microg-accounts").start();
    }

    private MicrogLogin() {}

    /** In place of AccountManager.addAccount. [type] is the account type, which tools/microg.py made microG's vendor
     *  id ("app.revanced"); its package is "<type>.android.gms". */
    public static AccountManagerFuture<Bundle> addAccount(AccountManager manager, String type, String tokenType, String[] features,
            Bundle options, Activity activity, AccountManagerCallback<Bundle> callback, Handler handler) {
        if (activity != null && type != null) {
            try {
                Intent signIn = signIn(activity, type);
                if (signIn != null) activity.startActivity(signIn);
                return null;   // Maps does not read the future; Android tells it when the account is there
            } catch (Throwable t) {
                Log.w(TAG, "microG's sign-in screen did not open; asking Android to add the account", t);
            }
        }
        return manager.addAccount(type, tokenType, features, options, activity, callback, handler);
    }

    /** In place of the startActivityForResult of Maps' account chooser's "add account" activity, which opens
     *  Settings' add-account page for the account types in [settings] (the page a restricted user is refused on). */
    public static void startSignIn(Activity activity, Intent settings, int requestCode) {
        try {
            String[] types = settings.getStringArrayExtra("account_types");
            Intent signIn = types == null || types.length == 0 ? settings : signIn(activity, types[0]);
            if (signIn == null) activity.finish();   // the account was in microG already: nothing to add
            else activity.startActivityForResult(signIn, requestCode);
        } catch (Throwable t) {
            Log.w(TAG, "microG's sign-in screen did not open; opening Settings' add-account page", t);
            activity.startActivityForResult(settings, requestCode);
        }
    }

    /** What a sign-in tap leads to: null when microG had an account Maps could not see (it shows now), else the
     *  intent of microG's own sign-in screen; the provider is asked again once a Maps screen is back. */
    private static Intent signIn(Activity activity, final String type) {
        final Application app = activity.getApplication();
        String gms = type + ".android.gms";
        int seen = AccountManager.get(app).getAccountsByType(type).length;
        if (reveal(app, type) > seen) {
            Toast.makeText(app, "Google account found in microG", Toast.LENGTH_LONG).show();
            return null;
        }
        Log.i(TAG, "sign-in: microG's own screen");
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) {   // a Maps screen is back
                app.unregisterActivityLifecycleCallbacks(this);
                reveal(app, type);
            }
            @Override public void onActivityCreated(Activity a, Bundle b) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
            @Override public void onActivityDestroyed(Activity a) {}
        });
        return new Intent(gms + ".auth.login.LOGIN").setPackage(gms);
    }

    /** Asks microG's account provider for its accounts, which makes them visible to this app. Returns how many. */
    static int reveal(Context context, String type) {
        try {
            Bundle b = context.getContentResolver().call(Uri.parse("content://" + type + ".android.gms.auth.accounts"), "get_accounts", type, new Bundle());
            Parcelable[] accounts = b == null ? null : b.getParcelableArray("accounts");
            int n = accounts == null ? 0 : accounts.length;
            Log.i(TAG, "microG lists " + n + " account(s) for this app");
            return n;
        } catch (Throwable t) {
            Log.w(TAG, "microG's account provider refused this app", t);   // an older microG without the spoof entries
            return 0;
        }
    }
}
