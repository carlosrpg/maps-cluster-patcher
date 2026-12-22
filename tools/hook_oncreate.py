"""Insert ClusterLayout.install(Application) as the first instruction of the Application's onCreate.

Usage: python -I hook_oncreate.py <decoded-dir> <application.class.Name>

Maps' manifest names a small Application class whose onCreate is inherited: the hook goes into the nearest
superclass that defines onCreate()V. p0 is the Application. Fails if none is found. Idempotent.
"""
import pathlib
import re
import sys

CALL = "invoke-static {p0}, Lcom/carlosrpg/mapscluster/ClusterLayout;->install(Landroid/app/Application;)V"


def smali_of(base, cls):
    found = list(pathlib.Path(base).glob(f"smali*/{cls}.smali"))
    return found[0] if found else None


def main(base, app_class):
    cls = app_class.replace(".", "/")
    while True:
        p = smali_of(base, cls)
        assert p, f"no smali for {cls}: onCreate()V not found in {app_class}'s own classes"
        text = p.read_text(encoding="utf-8")
        m = re.search(r"^\.method (?:public |protected )?(?:final )?onCreate\(\)V\s*$", text, re.M)
        if m:
            break
        cls = re.search(r"^\.super L(.+);", text, re.M).group(1)
    if CALL in text:
        print(f"onCreate already hooked in {cls}")
        return 0
    pos = text.index("\n", text.index(".locals", m.end())) + 1
    while re.match(r"\s*\.(annotation|param)\b", text[pos:]):   # these must stay before the first instruction
        pos = text.index("\n", text.index(".end annotation", pos)) + 1
    p.write_text(text[:pos] + "\n    " + CALL + "\n" + text[pos:], encoding="utf-8")
    print(f"onCreate hooked in {cls}")
    return 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
