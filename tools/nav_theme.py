"""Have the colours of a route follow the theme picked in Maps' settings, not the sun.

Usage: python -I nav_theme.py <decoded apk dir>

During a route Maps turns its theme off and asks its navigation night mode controller. With the navigation colour
scheme on automatic, that one answers by sunset and tunnels; it now reads Maps' theme setting, the way the dark mode
controller does, and answers NavTheme.dark(setting). A day or night scheme picked for navigation still wins. Both
classes are found by their own strings; fails if one, or the code expected in it, is not found.
"""
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))   # run with python -I, which leaves it out

from smali import smali_files, write_moved

NIGHT, DARK = '"GmmNavigationNightModeController"', '"DarkModeControllerImpl.getDarkModeState"'
HOOK = "Lcom/carlosrpg/mapscluster/NavTheme;->dark(Ljava/lang/Enum;)Z"
GAP = r"\s+(?:\.line \d+\s+)*"
# the dark mode controller reading its setting: preferences.get(key, enum class, default)
READ = re.compile(GAP.join([
    r"sget-object v1, (?P<key>L\S+)", r"const-class v2, (?P<enum>L\w+;)", r"sget-object v3, (?P<default>L\S+)",
    r"invoke-interface \{p0, v1, v2, v3\}, (?P<get>(?P<prefs>L\w+;)->\w+\(L\w+;Ljava/lang/Class;Ljava/lang/Enum;\)Ljava/lang/Enum;)"]))


def main(base):
    found = {NIGHT: [], DARK: []}
    for f in smali_files(base):
        text = f.read_text(encoding="utf-8")
        for label in found:
            if label in text:
                found[label].append((f, text))
    for label, files in found.items():
        assert len(files) == 1, f"{label}: {len(files)} classes, expected 1"
    (f, text), (_, dark) = found[NIGHT][0], found[DARK][0]

    read = READ.search(dark, dark.index(DARK))
    assert read, "the dark mode controller does not read its setting as expected"
    cls = re.search(r"^\.class [^\n]*(L\w+;)$", text, re.M).group(1)
    prefs = re.findall(rf"^\.field [^\n]*?(\w+):{re.escape(read['prefs'])}$", text, re.M)
    assert len(prefs) == 1, f"{cls}: {len(prefs)} preference fields, expected 1"
    # the automatic choice: night, or a tunnel, or asked for by another part of Maps
    flag = rf"iget-boolean (?:v0|p0), p0, {re.escape(cls)}->\w+:Z"
    auto = re.compile(GAP.join([flag, r"if-nez v0, (:\w+)", flag, r"if-nez v0, \1", flag, r"if-eqz p0, :\w+"]) + r"(?=\s+(?:\.line \d+\s+)*\1\n)")
    places = list(auto.finditer(text))
    assert len(places) == 1, f"{cls}: {len(places)} automatic choices, expected 1"
    m = places[0]
    start = text.rindex("\n.method ", 0, m.start())
    assert int(re.search(r"\.locals (\d+)", text[start:]).group(1)) >= 4, f"{cls}: too few registers"
    code = "\n    ".join([
        f"iget-object v0, p0, {cls}->{prefs[0]}:{read['prefs']}",
        f"sget-object v1, {read['key']}",
        f"const-class v2, {read['enum']}",
        f"sget-object v3, {read['default']}",
        f"invoke-interface {{v0, v1, v2, v3}}, {read['get']}",
        "move-result-object v0",
        f"invoke-static {{v0}}, {HOOK}",
        "move-result v0",
        "return v0"])
    write_moved(base, f, text[:m.start()] + code + text[m.end():])
    print(f"route colours follow Maps' theme: hooked in {cls}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
