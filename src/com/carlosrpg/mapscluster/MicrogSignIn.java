package com.carlosrpg.mapscluster;

import android.accounts.Account;
import android.accounts.AccountManager;
import android.accounts.AccountManagerCallback;
import android.accounts.AccountManagerFuture;
import android.accounts.AuthenticatorException;
import android.accounts.OnAccountsUpdateListener;
import android.accounts.OperationCanceledException;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Parcelable;
import android.util.Log;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Maps' Google sign-in, done as the patched Waze's: microG's own account picker, opened for a result.
 *
 * The picker (microG's AuthSignInActivity) lists microG's accounts and adds one on microG's own login screen. Picking
 * one makes it visible to Maps and comes back as the activity's result, which Maps gets as if Android had added the
 * account. Android itself is never asked to add one: a car's user is not allowed to ("your administrator").
 *
 * microG also keeps some calls for Google's apps, by their real signature (ReVanced GmsCore 0.3.13 does; Waze passes
 * because it is renamed). Without them Maps stays signed out after the pick, so the sign-in also asks for microG's
 * permission for them (ACCESS). Until that is given Maps gets no accounts, so its "sign in" button stays and asks again.
 *
 * tools/microg.py places the calls.
 */
public final class MicrogSignIn {
    private static final String TAG = "MapsMicrog";
    /** microG's account type and vendor id, tools/microg.py's default. */
    private static final String TYPE = "app.revanced";
    private static final String GMS = TYPE + ".android.gms";
    /** Maps' own. Google refuses the usual openid/email/profile to Maps ("unregistered scopes"). */
    private static final String SCOPE = "https://www.googleapis.com/auth/mobilemaps.firstparty";
    /** ReVanced GmsCore's name for it. MicroG RE names it differently, and does not need it for Maps. */
    private static final String ACCESS = TYPE + ".org.microg.gms.EXTENDED_ACCESS";
    private static final String NO_PICKER = "microG's account picker did not open";
    private static final int CANCELED = 16;   // Play services' CommonStatusCodes.CANCELED

    private MicrogSignIn() {}

    /** In place of AccountManager.addAccount, whose returned future Maps does not read: it waits for the callback. */
    public static AccountManagerFuture<Bundle> addAccount(AccountManager manager, String type, String tokenType,
            String[] features, Bundle options, final Activity activity, final AccountManagerCallback<Bundle> callback,
            Handler handler) {
        if (activity == null) {   // Maps found no screen to open the picker over
            Log.w(TAG, "sign-in without a screen");
            callback.run(new Answer(null));
            return null;
        }
        activity.runOnUiThread(new Runnable() {
            @Override public void run() {
                Picker picker = new Picker();
                picker.callback = callback;
                picker.before = Arrays.asList(accounts(activity));
                activity.getFragmentManager().beginTransaction().add(picker, TAG).commitAllowingStateLoss();
            }
        });
        return null;
    }

    /** In place of startActivityForResult in the account menu's "add account" activity, which opens Settings'
     *  add-account page. That activity closes on any result and Maps then takes the account that appeared. */
    public static void startPicker(Activity activity, Intent settings, int requestCode) {
        try {
            activity.startActivityForResult(pickerIntent(activity), requestCode);
            if (lacksAccess(activity)) activity.requestPermissions(new String[] {ACCESS}, 1);   // shown over the picker
        } catch (Exception e) {
            Log.w(TAG, NO_PICKER, e);   // no dialog: Android answers "cancelled" now, which closes this activity
            activity.finish();
        }
    }

    /** In place of GoogleAuthUtil's list of accounts: those microG has made visible to Maps. */
    public static Account[] accounts(Context context) {
        return lacksAccess(context) ? new Account[0] : visible(context);
    }

    private static Account[] visible(Context context) {
        return AccountManager.get(context).getAccountsByType(TYPE);
    }

    /** In place of GoogleAuthUtil's list of the accounts that have [features]. Blocks, as the original does. */
    public static Account[] accounts(Context context, String[] features) throws IOException {
        if (lacksAccess(context)) return new Account[0];
        try {
            return AccountManager.get(context).getAccountsByTypeAndFeatures(TYPE, features, null, null).getResult();
        } catch (OperationCanceledException | AuthenticatorException e) {
            throw new IOException(e);
        }
    }

    /** The picker, by class: its action is named differently in ReVanced GmsCore and in MicroG RE. It checks that
     *  the request names the app that opened it. tools/microg.py checks that Maps still has these constructors. */
    private static Intent pickerIntent(Context context) throws ReflectiveOperationException {
        Class<?> scope = Class.forName("com.google.android.gms.common.api.Scope");
        Class<?> options = Class.forName("com.google.android.gms.auth.api.signin.GoogleSignInOptions");
        Class<?> config = Class.forName("com.google.android.gms.auth.api.signin.internal.SignInConfiguration");
        ArrayList<Object> scopes = new ArrayList<>();
        scopes.add(scope.getConstructor(int.class, String.class).newInstance(1, SCOPE));
        Object request = options.getConstructor(int.class, ArrayList.class, Account.class, boolean.class, boolean.class,
                boolean.class, String.class, String.class, Map.class, String.class)
                .newInstance(3, scopes, null, false, false, false, null, null, new HashMap<>(), null);
        Object parcel = config.getConstructor(String.class, options).newInstance(context.getPackageName(), request);
        return new Intent().setClassName(GMS, "org.microg.gms.auth.signin.AuthSignInActivity")
                .putExtra("config", (Parcelable) parcel);
    }

    /** Whether the installed microG has the ACCESS permission and Maps does not hold it. */
    private static boolean lacksAccess(Context context) {
        try {
            context.getPackageManager().getPermissionInfo(ACCESS, 0);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        return context.checkSelfPermission(ACCESS) != PackageManager.PERMISSION_GRANTED;
    }

    /** A dialog, because the system draws a Toast and a car's system UI may not. */
    private static void tell(Activity activity, String text) {
        if (activity.isFinishing()) return;
        new AlertDialog.Builder(activity).setMessage(text).setPositiveButton(android.R.string.ok, null).show();
    }

    /** Opens the picker over [callback]'s screen and hands its answer to the callback. Public, with its implicit
     *  constructor, because Android recreates it by name when Maps was closed under the picker.
     *
     *  Maps selects the account when its list changes after the callback, and microG makes a picked account visible
     *  (the change) before the picker closes. So the callback gets the account as soon as it is visible. */
    public static final class Picker extends Fragment implements OnAccountsUpdateListener {
        AccountManagerCallback<Bundle> callback;
        List<Account> before = new ArrayList<>();
        /** Visible already, but kept from Maps for want of ACCESS: picking one changes nothing Maps would notice. */
        private List<Account> unnoticed = new ArrayList<>();

        @Override public void onCreate(Bundle saved) {
            super.onCreate(saved);
            setRetainInstance(true);
            AccountManager.get(getActivity()).addOnAccountsUpdatedListener(this, null, false);
            if (saved != null) return;   // recreated: the picker is open already
            try {
                startActivityForResult(pickerIntent(getActivity()), 1);
                if (lacksAccess(getActivity())) {
                    unnoticed = Arrays.asList(visible(getActivity()));
                    requestPermissions(new String[] {ACCESS}, 1);   // shown over the picker
                }
            } catch (Exception e) {
                Log.w(TAG, NO_PICKER, e);
                tell(getActivity(), "Google sign-in needs microG (" + GMS + ")");
                finish(null);
            }
        }

        @Override public void onDestroy() {
            AccountManager.get(getActivity()).removeOnAccountsUpdatedListener(this);
            super.onDestroy();
        }

        @Override public void onAccountsUpdated(Account[] all) {
            Account account = getActivity() == null ? null : added();
            if (account != null) answer(account);
        }

        @Override public void onActivityResult(int requestCode, int resultCode, Intent data) {
            Account account = null;
            int error = CANCELED;   // closed with Back: no data
            if (data != null) {
                data.setExtrasClassLoader(MicrogSignIn.class.getClassLoader());
                error = data.getIntExtra("errorCode", 0);
                account = picked(data.getParcelableExtra("googleSignInAccount"));
            }
            boolean refused = lacksAccess(getActivity());
            Log.i(TAG, "microG's picker: " + (account != null ? "an account" : "no account") + ", error " + error
                    + (refused ? ", no " + ACCESS : ""));
            if (error != CANCELED) {
                String problem = refused ? "To sign in, allow the permission Maps asks for"
                        : account == null ? "microG could not sign in (error " + error + ")"
                        : unnoticed.contains(account) ? "Close Maps and open it again to finish signing in" : null;
                if (problem != null) tell(getActivity(), problem);
            }
            finish(refused ? null : account);
        }

        /** The visible account named in [answer] (its field names are obfuscated, so by value), else the added one:
         *  microG makes a picked account visible before it asks Google for the answer. */
        private Account picked(Object answer) {
            if (answer != null) {
                try {
                    for (Field f : answer.getClass().getDeclaredFields()) {
                        f.setAccessible(true);
                        Object value = f.get(answer);
                        for (Account a : visible(getActivity())) if (a.name.equals(value)) return a;
                    }
                } catch (IllegalAccessException e) {
                    Log.w(TAG, "microG's answer cannot be read", e);
                }
            }
            return added();
        }

        /** The only account that is new to Maps, or null. */
        private Account added() {
            List<Account> added = new ArrayList<>(Arrays.asList(accounts(getActivity())));
            added.removeAll(before);
            return added.size() == 1 ? added.get(0) : null;
        }

        private void finish(Account account) {
            getFragmentManager().beginTransaction().remove(this).commitAllowingStateLoss();
            answer(account);
        }

        private void answer(Account account) {
            if (callback == null) return;   // answered, or Maps was closed under the picker
            AccountManagerCallback<Bundle> c = callback;
            callback = null;
            Log.i(TAG, "Maps gets " + (account != null ? "the account" : "no account"));
            c.run(new Answer(account));
        }
    }

    /** What AccountManager.addAccount answers: the account, or "cancelled" for none. */
    private static final class Answer implements AccountManagerFuture<Bundle> {
        private final Account account;

        Answer(Account account) { this.account = account; }

        @Override public Bundle getResult() throws OperationCanceledException {
            if (account == null) throw new OperationCanceledException();
            Bundle b = new Bundle();
            b.putString(AccountManager.KEY_ACCOUNT_NAME, account.name);
            b.putString(AccountManager.KEY_ACCOUNT_TYPE, account.type);
            return b;
        }

        @Override public Bundle getResult(long timeout, TimeUnit unit) throws OperationCanceledException { return getResult(); }
        @Override public boolean cancel(boolean mayInterrupt) { return false; }
        @Override public boolean isCancelled() { return account == null; }
        @Override public boolean isDone() { return true; }
    }
}
