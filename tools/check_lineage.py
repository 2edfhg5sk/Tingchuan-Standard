"""Detect upstream-only paths and declarations, including inside existing Kotlin files.
Run: python tools/check_lineage.py wbAura102.zip aura-main.zip [standard-project]
Uses local snapshots only. Run check_standard.py against the built APK as well.
"""
import hashlib
from pathlib import Path
import re
import sys
import zipfile

BASE = "c7abd4f98c81a058c79363caa90108ee8a5522ae8fb7a73f8ef5bf82b11662ed"
REFERENCE = "8aaa95536da4a296f8e2dec3797c4a9c91c3c5b30e1fdf938d6d86748291090b"
DECL = re.compile(r"(?m)^[ \t]*(?:(?:private|public|protected|internal|open|override|data|enum|sealed|abstract|inline|suspend|operator|actual|const|lateinit|tailrec|value|infix)\s+)*(?:fun\s+(?:<[^>\n]+>\s+)?(?:[\w<>?.]+\.)?|class\s+|object\s+|interface\s+|(?:val|var)\s+)([a-zA-Z]\w{2,})")
ALLOWED = {
    "data/AppLogManager.kt", "playback/SessionLyricsPlayer.kt",
    "data/WorkshopClient.kt", "data/WorkshopModels.kt", "data/WorkshopStore.kt",
    "ui/AuraWorkshopPage.kt", "ui/AuraWorkshopSheets.kt", "ui/WorkshopSourceHomePage.kt",
    "ui/AuraInputSheet.kt", "ui/HomeProfileHeader.kt", "ui/LocalHomePage.kt",
}
prefix = "java/btm/m/auraplayer/"


def snapshot(path, expected):
    if hashlib.sha256(Path(path).read_bytes()).hexdigest() != expected:
        raise SystemExit("Unreviewed source archive: " + path)
    with zipfile.ZipFile(path) as z:
        print("snapshot", z.comment.decode(), expected)
        return {k.split("/app/src/main/")[1]: z.read(k).decode("utf8")
                for k in z.namelist() if "/app/src/main/" in k and k.endswith(".kt")}


def symbols(src):
    return {(path, name) for path, code in src.items() for name in DECL.findall(code)}


def main():
    old, new, *paths = sys.argv[1:]
    root = Path(paths[0]) if paths else Path(__file__).resolve().parents[1]
    folder = root / "app/src/main"
    a, b = snapshot(old, BASE), snapshot(new, REFERENCE)
    c = {p.relative_to(folder).as_posix(): p.read_text("utf-8-sig") for p in folder.rglob("*.kt")}
    print("Kotlin files (local / reference / candidate):", len(a), len(b), len(c))
    missing = sorted(a.keys() - c.keys())
    overlap = (b.keys() - a.keys()) & c.keys()
    unexpected = sorted(overlap - {prefix + k for k in ALLOWED})
    print("original paths missing:", missing, "unreviewed paths:", unexpected)
    shared = sorted((symbols(b) - symbols(a)) & symbols(c))
    manifest = Path(__file__).with_name("standard-overlap.tsv")
    accepted = set(manifest.read_text("utf8").splitlines())
    delta = [p + "\t" + n for p, n in shared if p + "\t" + n not in accepted]
    print("shared paths:", len(overlap), "shared declaration names:", len(shared))
    print("unreviewed declarations:", delta)
    if missing or unexpected or delta:
        raise SystemExit(1)
    print("PASS source comparison (same-path names, not semantic equivalence)")


if __name__ == "__main__":
    main()
