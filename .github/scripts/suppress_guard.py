#!/usr/bin/env python3
"""Suppression allowlist guard (v3.89).

Lint errors were root-fixed to zero in v3.88 with no
baseline and no SuppressLint. This guard keeps it that
way: every @Suppress / @SuppressLint in main sources
must be an exact allowlisted (file, annotation, argument)
entry, and tools:ignore / lint.xml / a lint baseline may
never appear. Removing an entry is welcome — update the
allowlist in the same PR (ratchet only goes down).
"""
import pathlib
import re
import sys
from collections import Counter

ROOT = pathlib.Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main/java"
RES = ROOT / "app/src/main/res"

# (relative path, annotation, argument) -> count
ALLOWLIST = Counter({
    ("com/offerpk/musicdownloader/playback/BluetoothReceiver.kt",
     "Suppress", "DEPRECATION"): 1,
    ("com/offerpk/musicdownloader/update/InstallResultReceiver.kt",
     "Suppress", "DEPRECATION"): 1,
    ("com/offerpk/musicdownloader/update/SignerIdentity.kt",
     "Suppress", "DEPRECATION"): 3,
    ("com/offerpk/musicdownloader/update/UpdateViewModel.kt",
     "Suppress", "DEPRECATION"): 4,
    ("com/offerpk/musicdownloader/widget/NowPlayingWidgetProvider.kt",
     "SuppressLint", "NewApi"): 1,
    ("com/offerpk/musicdownloader/ai/AiSongs.kt",
     "Suppress", "DEPRECATION"): 1,
    ("com/offerpk/musicdownloader/AppViewModelFactory.kt",
     "Suppress", "UNCHECKED_CAST"): 1,
    ("com/offerpk/musicdownloader/MusicApp.kt",
     "Suppress", "UnspecifiedRegisterReceiverFlag"): 1,
    # v4.56: official YouTube IFrame embed needs JS;
    # file/content access off, base URL youtube.com only.
    ("com/offerpk/musicdownloader/ui/PodcastVideo.kt",
     "SuppressLint", "SetJavaScriptEnabled"): 1,
})

ANNOTATION = re.compile(
    r'@(SuppressLint|Suppress)\(\s*"([^"]+)"\s*\)'
)


def scan(root=ROOT):
    main = root / "app/src/main/java"
    found = Counter()
    for path in sorted(main.rglob("*.kt")):
        text = path.read_text(errors="replace")
        # Strip line comments so a mention in prose is
        # not counted as a real annotation.
        text = re.sub(r"//[^\n]*", "", text)
        for annotation, argument in ANNOTATION.findall(text):
            found[(
                path.relative_to(main).as_posix(),
                annotation,
                argument,
            )] += 1
    return found


def problems(root=ROOT):
    found = scan(root)
    issues = []
    for entry, count in sorted(found.items()):
        allowed = ALLOWLIST.get(entry, 0)
        if count > allowed:
            issues.append(
                f"new suppression {entry} x{count} "
                f"(allowlisted x{allowed}) — root-fix it "
                "or justify + allowlist in the same PR"
            )
    for entry, count in sorted(ALLOWLIST.items()):
        if found.get(entry, 0) < count:
            issues.append(
                f"stale allowlist entry {entry} x{count} "
                f"(found x{found.get(entry, 0)}) — remove "
                "it so the ratchet only goes down"
            )
    res = root / "app/src/main/res"
    for path in sorted(res.rglob("*.xml")):
        if "tools:ignore" in path.read_text(errors="replace"):
            issues.append(
                f"tools:ignore in {path.relative_to(root)}"
            )
    for name in ("lint.xml", "lint-baseline.xml"):
        for path in sorted(root.rglob(name)):
            if ".git" not in path.parts:
                issues.append(
                    f"lint config/baseline present: "
                    f"{path.relative_to(root)}"
                )
    return issues


def main():
    issues = problems()
    if issues:
        for issue in issues:
            print(f"::error::suppress-guard: {issue}")
        return 1
    print(
        "suppress-guard: "
        f"{sum(ALLOWLIST.values())} allowlisted, no new "
        "suppression, no tools:ignore, no baseline"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
