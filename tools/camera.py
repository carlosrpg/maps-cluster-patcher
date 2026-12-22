"""Let ClusterLayout decide where the map's camera target (the car, while navigating) sits in a window on the cluster.

Usage: python -I camera.py <decoded apk dir>

Maps' camera position carries a "look-ahead": the target's place in the window, x and y in -1..1 from the centre.
Its class is found by its toString labels; in its constructor the look-ahead argument goes through
ClusterLayout.lookAhead(Object) before it is stored. Fails if the class or the store is not found.
"""
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))   # run with python -I, which leaves it out

from smali import smali_files, write_moved

LABELS = ['"lookAhead"', '"targetAltitudeStrength"', '"verticalFov"', '"bearing"']
HOOK = "Lcom/carlosrpg/mapscluster/ClusterLayout;->lookAhead(Ljava/lang/Object;)Ljava/lang/Object;"
# the look-ahead is normalised by a static method of its own class just before it is stored
NORMALISE = re.compile(r"^(\s*)invoke-static \{(p\d+)\}, (L\w+;)->\w+\(\3\)\3\s*$", re.M)


def main(base):
    hooked = 0
    for f in smali_files(base):
        text = f.read_text(encoding="utf-8")
        if not all(label in text for label in LABELS):
            continue
        start = text.index(".method public constructor <init>(")
        end = text.index(".end method", start)
        m = NORMALISE.search(text, start, end)
        assert m, f"camera position constructor in {f.name}: the look-ahead is not normalised as expected"
        ind, reg, cls = m.groups()
        call = f"{ind}invoke-static {{{reg}}}, {HOOK}\n{ind}move-result-object {reg}\n{ind}check-cast {reg}, {cls}\n"
        write_moved(base, f, text[:m.start()] + call + text[m.start():])
        hooked += 1
        print(f"camera look-ahead hooked in {f.stem} (look-ahead class {cls})")
    assert hooked == 1, f"camera position class: {hooked} matches, expected 1"
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
