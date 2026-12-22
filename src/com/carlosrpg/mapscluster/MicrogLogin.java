package com.carlosrpg.mapscluster;

import android.accounts.AccountManager;
import android.accounts.AccountManagerCallback;
import android.accounts.AccountManagerFuture;
import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;

/**
 * Maps' "sign in" and "add another account" ask Android's AccountManager to add an account. A car's user is often
 * restricted from that (no_modify_accounts): Android answers "this change isn't allowed by your administrator" and
 * nothing is added. microG's own sign-in screen adds the account itself, which that restriction does not stop, so
 * tools/microg.py routes Maps' AccountManager.addAccount calls here.
 */
public final class MicrogLogin {
    private static final String TAG = "MapsMicrog";

    private MicrogLogin() {}

    /** In place of AccountManager.addAccount: microG's sign-in screen, opened over [activity]. [type] is the account
     *  type, which tools/microg.py made microG's vendor id ("app.revanced"); its package is "<type>.android.gms". */
    public static AccountManagerFuture<Bundle> addAccount(AccountManager manager, String type, String tokenType, String[] features,
            Bundle options, Activity activity, AccountManagerCallback<Bundle> callback, Handler handler) {
        if (activity != null && type != null) {
            String gms = type + ".android.gms";
            try {
                activity.startActivity(new Intent(gms + ".auth.login.LOGIN").setPackage(gms));
                Log.i(TAG, "sign-in: microG's own screen");
                return null;   // Maps does not read the future; it sees the new account as Android announces it
            } catch (Throwable t) {
                Log.w(TAG, "microG's sign-in screen did not open; asking Android to add the account", t);
            }
        }
        return manager.addAccount(type, tokenType, features, options, activity, callback, handler);
    }
}
