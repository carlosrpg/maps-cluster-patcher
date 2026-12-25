"""Have Maps's screens go through UiScale.scaled, which draws them at the size picked for the centre display.

Usage: python -I ui_scale.py <decoded-dir>

The call goes first in attachBaseContext(Context) of the nearest superclass of MapsActivity that defines
it: the base of Maps's other screens too. Fails if there is none. Idempotent.
"""
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).parent))
from smali import find_class, write_moved  # noqa: E402

MAIN = "com/google/android/maps/MapsActivity"
CALL = "invoke-static {p1}, Lcom/carlosrpg/mapscluster/UiScale;->scaled(Landroid/content/Context;)Landroid/content/Context;"


def main(base):
    cls = MAIN
    while True:
        p = find_class(base, cls)
        assert p, f"no smali for {cls}: attachBaseContext not found above {MAIN}"
        text = p.read_text(encoding="utf-8")
        m = re.search(r"^\.method [^\n]*\battachBaseContext\(Landroid/content/Context;\)V\n\s*\.locals \d+\n", text, re.M)
        if m:
            break
        cls = re.search(r"^\.super L(.+);", text, re.M).group(1)
    if CALL in text:
        print(f"screen size already hooked in {cls}")
        return 0
    text = text[:m.end()] + f"\n    {CALL}\n\n    move-result-object p1\n" + text[m.end():]
    write_moved(base, p, text)
    print(f"screen size hooked in {cls}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
