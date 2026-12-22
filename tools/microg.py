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
The manifest side (spoof meta-data, queries, c2dm names) is manifest.add_microg, run by assemble.py.
"""
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))   # run with python -I, which leaves it out

from smali import smali_files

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


def main(base, vendor="app.revanced"):
    renamed = availability = verifier = 0
    for f in smali_files(base):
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
        if new != text:
            f.write_text(new, encoding="utf-8")
    # fail loudly: a Maps that moved these checks would otherwise build and silently refuse microG
    assert renamed, "no com.google.android.gms literal found"
    assert availability == 1, f"GooglePlayServicesUtil availability check: {availability} matches, expected 1"
    assert verifier >= 3, f"GoogleSignatureVerifier: only {verifier} boolean checks found"
    print(f"microG ({vendor}.android.gms): {renamed} files renamed, availability check forced, "
          f"{verifier} signature checks forced")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
