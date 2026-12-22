"""Add ClusterMapsActivity, the window QuickSettings opens on the instrument cluster, to a decoded Maps.

Usage: python -I cluster_activity.py <decoded-dir>

It is Maps' own screen (a subclass of com.google.android.maps.MapsActivity, made non-final for it) declared with a
standard launch mode (assemble.py adds the manifest entry, a copy of MapsActivity's without its intent filters).
MapsActivity is singleTask: a second window started through it lands on Maps' own task and moves it. A class of its
own, opened as a document task, is matched only by itself, so Maps' own window stays on the centre display.
Fails if MapsActivity is missing or has no public no-argument constructor.
"""
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))   # run with python -I, which leaves it out

from smali import find_class, spare_dir

MAIN = "com/google/android/maps/MapsActivity"
NAME = "com/carlosrpg/mapscluster/ClusterMapsActivity"


def main(base):
    path = find_class(base, MAIN)
    assert path, f"{MAIN}.smali not found"
    text = path.read_text(encoding="utf-8")
    assert re.search(r"^\.method public constructor <init>\(\)V$", text, re.M), "MapsActivity has no public <init>()V"
    text, n = re.subn(rf"^\.class public final (L{MAIN};)$", r".class public \1", text, count=1, flags=re.M)
    assert n == 1 or re.search(rf"^\.class public L{MAIN};$", text, re.M), "MapsActivity class line not found"
    path.write_text(text, encoding="utf-8")
    out = spare_dir(base) / (NAME + ".smali")
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(f".class public L{NAME};\n.super L{MAIN};\n.source \"ClusterMapsActivity.java\"\n\n"
                   ".method public constructor <init>()V\n    .locals 0\n\n"
                   f"    invoke-direct {{p0}}, L{MAIN};-><init>()V\n\n    return-void\n.end method\n", encoding="utf-8")
    print("ClusterMapsActivity added (MapsActivity made non-final)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
