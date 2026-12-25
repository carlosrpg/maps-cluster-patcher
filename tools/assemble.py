"""Assemble the patched APK: rebuilt dex from apktool, everything else from the original.

Usage: python -I assemble.py <original.apk> <apktool-build.apk> <patch.dex> <out.apk>
apktool's rebuild can corrupt resources on Windows (names colliding by case), so only its classes*.dex are taken;
res/, lib/, resources.arsc and the manifest are copied byte-for-byte from the original. The patch classes are
appended as the next classesN+1.dex.
VERSION_NAME (env) replaces the manifest's versionName; MICROG_SIGNATURE (env) adds microG's manifest entries.
"""
import os
import pathlib
import sys
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))   # run with python -I, which leaves it out

from manifest import add_element, add_microg, add_permission, copy_activity, set_version_name


def main(original, built, patch_dex, out):
    with zipfile.ZipFile(built) as b:
        dex = {n: b.read(n) for n in b.namelist() if n.startswith("classes") and n.endswith(".dex")}
    assert dex, "apktool build produced no dex"
    with zipfile.ZipFile(original) as src:
        # the updater (Updater.java) installs the next release itself
        manifest = add_permission(src.read("AndroidManifest.xml"), "android.permission.REQUEST_INSTALL_PACKAGES")
        # the window QuickSettings opens on the cluster (tools/cluster_activity.py adds the class)
        manifest = copy_activity(manifest, "com.google.android.maps.MapsActivity", "com.carlosrpg.mapscluster.ClusterMapsActivity")
        # UiScale asks QuickSettings for the size: Android 11 hides other apps unless they are named
        manifest = add_element(manifest, "package", {"name": "com.carlosrpg.cherry.quicksettings"}, parent="queries")
        if os.environ.get("VERSION_NAME"):   # the full version patch.sh computed (Maps' + our build)
            manifest = set_version_name(manifest, os.environ["VERSION_NAME"])
            print(f"versionName {os.environ['VERSION_NAME']}")
        if os.environ.get("MICROG_SIGNATURE"):
            manifest = add_microg(manifest, os.environ["MICROG_SIGNATURE"])
            print("microG spoof meta-data, queries and c2dm names added")
        names = src.namelist()
        count = sum(1 for n in names if n.startswith("classes") and n.endswith(".dex"))
        # dex the rebuild has beyond the original's (classes the tools moved out of Maps' full dex files), in order
        extra = sorted((n for n in dex if n not in names), key=lambda n: int(n[7:-4]))
        assert [int(n[7:-4]) for n in extra] == list(range(count + 1, count + 1 + len(extra))), f"gap in dex numbering: {extra}"
        next_dex = f"classes{count + len(extra) + 1}.dex"
        with zipfile.ZipFile(out, "w") as dst:
            for info in src.infolist():
                data = manifest if info.filename == "AndroidManifest.xml" else dex.get(info.filename) or src.read(info)
                dst.writestr(info, data, compress_type=info.compress_type)
            for n in extra:
                dst.writestr(n, dex[n], compress_type=zipfile.ZIP_STORED)
            dst.write(patch_dex, next_dex, compress_type=zipfile.ZIP_STORED)
    print(f"assembled: {len(dex)} rebuilt dex ({len(extra)} new), patch classes as {next_dex}, resources/libs from original")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:5]))
