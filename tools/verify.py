"""Check the patched APK: patch classes present, hook wired, nothing but dex and the manifest changed.

Usage: python -I verify.py <out.apk> <original.apk>
"""
import re
import sys
import zipfile

MARK = b"Lcom/carlosrpg/mapscluster/ClusterLayout;"


def dex_index(n):
    mid = n[len("classes"):-len(".dex")]
    return int(mid) if mid else 1


def is_signing(n):
    # v1 signature files and Google's source stamp; re-signing legitimately rewrites these.
    return n == "stamp-cert-sha256" or bool(re.fullmatch(r"META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC))", n))


def main(out, original):
    with zipfile.ZipFile(out) as z, zipfile.ZipFile(original) as o:
        dexes = sorted((n for n in z.namelist() if n.startswith("classes") and n.endswith(".dex")), key=dex_index)
        ours = z.read(dexes[-1])
        kept = set(z.namelist())
        missing = {n for n in set(o.namelist()) - kept if not is_signing(n)}
        # sizes and CRCs from the zip directory: the APK is 300 MB, so entries are not read twice
        changed = [i.filename for i in o.infolist()
                   if i.filename in kept and not i.filename.endswith(".dex") and not is_signing(i.filename)
                   and i.filename != "AndroidManifest.xml"
                   and (i.CRC, i.file_size) != (z.getinfo(i.filename).CRC, z.getinfo(i.filename).file_size)]
        hooked = any(MARK in z.read(n) for n in dexes[:-1])
    problems = []
    if missing:
        problems.append(f"entries lost: {sorted(missing)[:5]}")
    if changed:
        problems.append(f"non-dex entries changed: {changed[:5]}")
    if MARK not in ours:
        problems.append(f"patch classes not in {dexes[-1]}")
    if not hooked:
        problems.append("Application onCreate hook not found in any original dex")
    for p in problems:
        print("FAIL", p)
    if problems:
        return 1
    print("verify ok: patch classes added, onCreate hooked, resources/libs untouched")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
