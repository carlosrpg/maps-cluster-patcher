"""Shared by the smali tools: Maps' dex files are full (65536 method references each), so a class that gains a
call to the patch classes moves to a dex of its own, built after Maps' last one."""
import pathlib


def smali_files(base):
    return [f for d in sorted(pathlib.Path(base).iterdir()) if d.name.startswith("smali") for f in d.glob("**/*.smali")]


def find_class(base, cls):
    """The smali file of class cls ("a/b/C"), or None."""
    found = list(pathlib.Path(base).glob(f"smali*/{cls}.smali"))
    return found[0] if found else None


def spare_dir(base):
    """The directory of the extra dex, the same one on every call for this decoded tree."""
    base = pathlib.Path(base)
    mark = base / "spare-dex.txt"
    if not mark.exists():
        count = sum(1 for d in base.iterdir() if d.name.startswith("smali"))
        mark.write_text(f"smali_classes{count + 1}", encoding="utf-8")
    return base / mark.read_text(encoding="utf-8")


def write_moved(base, f, text):
    """Writes text as class file f's new content, in the spare dex."""
    spare = spare_dir(base)
    f = pathlib.Path(f)
    moved = spare.joinpath(*f.relative_to(base).parts[1:])
    moved.parent.mkdir(parents=True, exist_ok=True)
    moved.write_text(text, encoding="utf-8")
    if moved != f:
        f.unlink()
    return moved
