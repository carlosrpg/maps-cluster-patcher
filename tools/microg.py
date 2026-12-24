"""microG support: point Maps' bundled Play-services client at microG (ReVanced/Morphe GmsCore) instead of Google's.

Usage: python -I microg.py <decoded apk dir> [vendor]     (vendor default: app.revanced, i.e. app.revanced.android.gms)

The same changes as ReVanced/Morphe's "GmsCore support" patch, found by stable strings, not obfuscated names:
1. String literals naming Google's services package, and the permissions, actions and provider authorities microG
   serves under its own name, move from com.google.* to <vendor>.* (content:// URIs too).
2. GooglePlayServicesUtil's availability check (the (Context, int) method of the class that reads the
   "com.google.android.gms.version" meta-data) returns 0 (SUCCESS): it would reject microG's signature, and the
   missing Play Store.
3. Every boolean check of GoogleSignatureVerifier (the class that reports "Unable to obtain package certificate
   history.") returns true, so the client trusts microG's service.
4. The Google account type, "com.google", becomes microG's (<vendor>): Maps lists, adds and asks tokens for accounts
   through Android's AccountManager too, and microG keeps its accounts under its own type.
5. Sign-in opens microG's own account picker, as the patched Waze's does (MicrogSignIn). Maps' three ways to add an
   account go there: its two AccountManager.addAccount calls (their results are not used, which the tool checks) and
   the "add account" activity that opens Settings' add-account page. A car's user is not allowed to add an account
   through Android ("your administrator"), so nothing here falls back to it.
6. GoogleAuthUtil lists accounts through Android (MicrogSignIn.accounts), and a refusal by microG's auth service is
   the IOException Maps expects of a service it cannot reach. ReVanced GmsCore 0.3.13 answers its account list and
   the account capabilities only to an app with Google's real signature or its EXTENDED_ACCESS permission, which the
   sign-in asks for. Waze, being renamed, passes that check.
7. The fused location client's requestLocationUpdates and removeLocationUpdates tell FusedShim about each callback:
   these microG builds have no location service, so Maps' position outside a route would never update. FusedShim
   feeds the callbacks from the device's GPS.
8. The receiver that renews Maps' geofences after a boot or an update does nothing (skip_receiver).
The manifest side (spoof meta-data, queries, c2dm names, EXTENDED_ACCESS) is manifest.add_microg, run by assemble.py.
"""
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))   # run with python -I, which leaves it out

from smali import find_class, smali_files, write_moved

# after "com.google.": the names microG answers under its vendor id (ReVanced GmsCoreSupportPatch's lists)
NAMES = [
    "android.gms",
    # permissions
    "android.c2dm.permission.RECEIVE", "android.c2dm.permission.SEND", "android.gms.auth.api.phone.permission.SEND",
    "android.gms.permission.AD_ID", "android.gms.permission.AD_ID_NOTIFICATION", "android.gms.permission.CAR_FUEL",
    "android.gms.permission.CAR_INFORMATION", "android.gms.permission.CAR_MILEAGE", "android.gms.permission.CAR_SPEED",
    "android.gms.permission.CAR_VENDOR_EXTENSION", "android.googleapps.permission.GOOGLE_AUTH",
    "android.googleapps.permission.GOOGLE_AUTH.cp", "android.googleapps.permission.GOOGLE_AUTH.local",
    "android.googleapps.permission.GOOGLE_AUTH.mail", "android.googleapps.permission.GOOGLE_AUTH.writely",
    "android.gtalkservice.permission.GTALK_SERVICE", "android.providers.gsf.permission.READ_GSERVICES",
    # actions
    "android.c2dm.intent.RECEIVE", "android.c2dm.intent.REGISTER", "android.c2dm.intent.UNREGISTER",
    "android.contextmanager.service.ContextManagerService.START", "android.gcm.intent.SEND",
    "android.gms.accounts.ACCOUNT_SERVICE", "android.gms.accountsettings.ACCOUNT_PREFERENCES_SETTINGS",
    "android.mobstore.service.START", "iid.TOKEN_REQUEST", "android.gms.location.places.ui.PICK_PLACE",
]
AUTHORITIES = ["android.gms.auth.accounts", "android.gms.chimera", "android.gms.fonts", "android.gms.phenotype",
               "android.gsf.gservices", "android.gsf.subscribedfeeds", "settings"]
NAMES += AUTHORITIES

AVAILABILITY = ['"com.google.android.gms.version"', '"android.hardware.type.embedded"']
VERIFIER = '"Unable to obtain package certificate history."'


def rename(text, vendor):
    """String literals: the listed names exactly, and content:// URIs on the listed authorities."""
    def literal(m):
        s = m.group(1)
        for n in NAMES:
            if s == "com.google." + n:
                return f'"{vendor}.{n}"'
        for a in AUTHORITIES:
            p = "content://com.google." + a
            if s == p or s.startswith(p + "/"):
                return f'"content://{vendor}.{a}{s[len(p):]}"'
        return m.group(0)
    text = re.sub(r'"((?:content://)?com\.google\.[^"\\]*)"', literal, text)
    # the account type: Maps also asks Android's AccountManager itself, where microG's accounts are of its own type
    return text.replace('"com.google"', f'"{vendor}"')


def force_return(text, signature, value):
    """Make every method matching signature (a regex on the .method line) return the constant value first."""
    count = 0

    def body(m):
        nonlocal count
        count += 1
        locals_ = max(int(m.group(2)), 1)
        # method annotations and params must stay before the first instruction
        return f"{m.group(1)}    .locals {locals_}\n{m.group(3)}    const/4 v0, {value}\n    return v0\n"
    text = re.sub(r"(^\.method [^\n]*" + signature + r"\n)\s*\.locals (\d+)\n"
                  r"((?:\s*\.(?:annotation|param)\b(?:(?!\.method ).)*?\.end (?:annotation|param)\n)*)",
                  body, text, flags=re.M | re.S)
    return text, count


SIGN_IN = "Lcom/carlosrpg/mapscluster/MicrogSignIn;"
ADD_ACCOUNT_SIG = ("(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;Landroid/os/Bundle;Landroid/app/Activity;"
                   "Landroid/accounts/AccountManagerCallback;Landroid/os/Handler;)Landroid/accounts/AccountManagerFuture;")
ADD_ACCOUNT = re.compile(r"invoke-virtual/range (\{\w+ \.\. \w+\}), Landroid/accounts/AccountManager;->addAccount"
                         + re.escape(ADD_ACCOUNT_SIG) + r"(\n(?:\s*\n|\s*\.line \d+\n)*\s*move-result-object)?")
SETTINGS_ADD = '"android.settings.ADD_ACCOUNT_SETTINGS"'
START_FOR_RESULT = re.compile(r"invoke-virtual (\{p0, \w+, \w+\}), L[^;]+;->startActivityForResult\(Landroid/content/Intent;I\)V")
GEOFENCE_RECEIVER = "/com/google/android/apps/gmm/geofence/RestartDetectionBroadcastReceiver.smali"
AUTH_UTIL = '"SecurityException while binding to Auth service."'

# what MicrogSignIn builds microG's request with, by reflection: smali file under com/google/android/gms -> constructor
CONSTRUCTORS = {
    "common/api/Scope": "(ILjava/lang/String;)V",
    "auth/api/signin/GoogleSignInOptions": "(ILjava/util/ArrayList;Landroid/accounts/Account;ZZZLjava/lang/String;"
                                           "Ljava/lang/String;Ljava/util/Map;Ljava/lang/String;)V",
    "auth/api/signin/internal/SignInConfiguration":
        "(Ljava/lang/String;Lcom/google/android/gms/auth/api/signin/GoogleSignInOptions;)V",
}


def check_constructors(base):
    for cls, sig in CONSTRUCTORS.items():
        f = find_class(base, "com/google/android/gms/" + cls)
        assert f and ".method public constructor <init>" + sig in f.read_text(encoding="utf-8"), f"{cls}: no public constructor {sig}"


def add_account(text):
    """AccountManager.addAccount(...) -> MicrogSignIn.addAccount(manager, ...), the same registers. Returns (text, count)."""
    def call(m):
        assert not m.group(2), "an addAccount call whose result is used"
        return f"invoke-static/range {m.group(1)}, {SIGN_IN}->addAccount(Landroid/accounts/AccountManager;" + ADD_ACCOUNT_SIG[1:]
    new, n = ADD_ACCOUNT.subn(call, text)
    assert "AccountManager;->addAccount(" not in new, "an addAccount call in a form the tool does not know"
    return new, n


def settings_add_account(text):
    """The activity's startActivityForResult(settings intent, code) -> MicrogSignIn.startPicker(this, intent, code)."""
    at = text.index(SETTINGS_ADD)
    m = START_FOR_RESULT.search(text, at, text.index(".end method", at))
    assert m, "the add-account activity does not start Settings as expected"
    call = f"invoke-static {m.group(1)}, {SIGN_IN}->startPicker(Landroid/app/Activity;Landroid/content/Intent;I)V"
    return text[:m.start()] + call + text[m.end():]


def auth_util(text):
    """GoogleAuthUtil: its two account lists come from MicrogSignIn, and its service call turns a SecurityException
    from microG into the IOException it makes of a RemoteException."""
    for args, params in (("p0", "Landroid/content/Context;"), ("p0, p1", "Landroid/content/Context;[Ljava/lang/String;")):
        text, n = re.subn(r"(^\.method public static \w+\(" + re.escape(params) + r"\)\[Landroid/accounts/Account;\n\s*\.locals \d+\n)",
                          lambda m: f"{m.group(1)}\n    invoke-static {{{args}}}, {SIGN_IN}->accounts({params})[Landroid/accounts/Account;\n\n"
                                    "    move-result-object p0\n\n    return-object p0\n", text, flags=re.M)
        assert n == 1, f"GoogleAuthUtil's account list ({params}): {n} matches, expected 1"
    start = text.rindex("\n.method ", 0, text.index(AUTH_UTIL))
    end = text.index("\n.end method", start)
    call, n = re.subn(r"^(\s*\.catch )Landroid/os/RemoteException;( .*)$", r"\g<0>\n\1Ljava/lang/SecurityException;\2",
                      text[start:end], flags=re.M)
    assert n, "GoogleAuthUtil's service call does not catch RemoteException"
    return text[:start] + call + text[end:]


FUSED = "Lcom/google/android/gms/location/FusedLocationProviderClient;"
LISTENER = "Lcom/google/android/gms/location/LocationListener;"
SHIM = "Lcom/carlosrpg/mapscluster/FusedShim;"
FUSED_METHOD = re.compile(r"^(\.method public (?:final )?(requestLocationUpdates|removeLocationUpdates)\(([^)]*)\)[^\n]*\n\s*\.locals \d+\n)"
                          r"((?:\s*\.(?:annotation|param)\b(?:(?!\.method ).)*?\.end (?:annotation|param)\n)*)", re.M | re.S)


def fused_location(text, callback):
    """In the fused client's implementation: each requestLocationUpdates / removeLocationUpdates that takes a
    callback or a listener first hands it to FusedShim.start / stop. Returns (text, count)."""
    count = 0

    def hook(m):
        nonlocal count
        params = re.findall(r"\[*(?:L[^;]+;|[ZBCSIJFD])", m.group(3))
        assert not any(p in "JD" for p in params), "a wide parameter shifts the registers"
        at = [i for i, p in enumerate(params) if p in (callback, LISTENER)]
        if not at:
            return m.group(0)
        count += 1
        name = "start" if m.group(2) == "requestLocationUpdates" else "stop"
        return f"{m.group(1)}{m.group(4)}\n    invoke-static {{p{at[0] + 1}}}, {SHIM}->{name}(Ljava/lang/Object;)V\n"
    return FUSED_METHOD.sub(hook, text), count


def skip_receiver(text):
    """onReceive does nothing. For the receiver that renews Maps' geofences after a boot or an update: it waits for
    microG's answer, which ReVanced GmsCore 0.3.13 never gives, and after a minute Android closes Maps for it."""
    text, n = re.subn(r"(^\.method public final onReceive\(.*\n\s*\.locals \d+\n)", r"\1\n    return-void\n", text, flags=re.M)
    assert n == 1, f"geofence receiver: {n} onReceive methods, expected 1"
    return text


def main(base, vendor="app.revanced"):
    renamed = availability = verifier = sign_in = settings = auth = fused = receiver = 0
    check_constructors(base)
    files = smali_files(base)
    # the callback type of the fused client: what its interface's removeLocationUpdates takes besides an intent or a listener
    interface = [f for f in files if f.as_posix().endswith("com/google/android/gms/location/FusedLocationProviderClient.smali")]
    assert len(interface) == 1, "FusedLocationProviderClient interface not found"
    callbacks = set(re.findall(r"removeLocationUpdates\((L[^;]+;)\)", interface[0].read_text(encoding="utf-8")))
    callbacks -= {"Landroid/app/PendingIntent;", LISTENER}
    assert len(callbacks) == 1, f"fused location callback type: {callbacks}"
    callback = callbacks.pop()
    for f in files:
        text = f.read_text(encoding="utf-8")
        # the checks are found in Maps' own text, before the rename moves the names they are found by
        is_availability = all(a in text for a in AVAILABILITY)
        new = rename(text, vendor)
        renamed += new != text
        if is_availability:
            new, n = force_return(new, r" \w+\(Landroid/content/Context;I\)I", "0x0")
            availability += n
        if VERIFIER in new:
            new, n = force_return(new, r"\)Z", "0x1")
            verifier += n
        if f".implements {FUSED}" in new:
            new, n = fused_location(new, callback)
            fused += n
            f = write_moved(base, f, new)   # a new method reference: the class moves to the spare dex
        elif f.as_posix().endswith(GEOFENCE_RECEIVER):
            f.write_text(skip_receiver(new), encoding="utf-8")
            receiver += 1
        elif SETTINGS_ADD in new:
            new = settings_add_account(new)
            settings += 1
            f = write_moved(base, f, new)   # a new method reference: the class moves to the spare dex
        elif AUTH_UTIL in new:
            new = auth_util(new)
            auth += 1
            f = write_moved(base, f, new)   # a new method reference: the class moves to the spare dex
        elif "AccountManager;->addAccount(" in new:
            new, n = add_account(new)
            sign_in += n
            f = write_moved(base, f, new)   # a new method reference: the class moves to the spare dex
        elif new != text:
            f.write_text(new, encoding="utf-8")
    # fail loudly: a Maps that moved these checks would otherwise build and silently refuse microG
    assert renamed, "no com.google.android.gms literal found"
    assert availability == 1, f"GooglePlayServicesUtil availability check: {availability} matches, expected 1"
    assert verifier >= 3, f"GoogleSignatureVerifier: only {verifier} boolean checks found"
    assert sign_in >= 1, "no AccountManager.addAccount call found"
    assert settings == 1, f"add-account activity that opens Settings: {settings} found, expected 1"
    assert auth == 1, f"GoogleAuthUtil: {auth} found, expected 1"
    assert receiver == 1, f"geofence receiver: {receiver} found, expected 1"
    assert fused >= 2, f"fused location client: only {fused} request/remove methods with a callback found"
    print(f"microG ({vendor}.android.gms): {renamed} files renamed, availability check forced, "
          f"{verifier} signature checks forced, {sign_in} add-account calls and the add-account activity to microG's "
          f"picker, account lists from Android, geofence receiver off, "
          f"{fused} fused-location methods fed from GPS")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
