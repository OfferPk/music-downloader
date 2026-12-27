#!/usr/bin/env python3
"""Release-notes ("what's new") pipeline for the rolling release.

Source of truth: ``release-notes.txt`` in the repo root, edited in the
same pull request as the version bump. Lines starting with ``#`` are
comments. The publish job runs this script to turn that file into

* the ``notes`` field of ``version.json`` (read by the in-app update
  prompt; older app versions simply ignore the extra field), and
* the "What's new:" section of the GitHub release body (the app's
  fallback update check reads it when version.json is unreachable).

Safety rules, so notes can never break a publish or the app:

* Notes are data, never shell text: the workflow passes them through
  files and ``json.dump`` only, never through shell interpolation.
* Sanitising strips comment lines, control characters, and any line
  that looks like ``versionCode:`` / ``versionName:`` / ``apkSize:`` /
  ``apkSha256:`` (so notes can never spoof the version or the APK
  checksum the fallback parser reads first).
* Shown text is capped at 500 characters, matching the cap the app
  applies when displaying it. ``--check`` (run on every pull request)
  fails above the cap so the author shortens the text instead of the
  publish job silently truncating it; generation still caps
  defensively in case a change lands without the check.
* The ``# version: X.Y`` marker is REQUIRED (v3.70): ``--check``
  fails when the file is missing, has no marker, has no notes
  text, or the marker does not match ``app/build.gradle.kts`` —
  so a version bump can never ship stale or missing what's-new
  text by forgetting this file. At publish time a missing or
  mismatched marker drops the notes (never stale text) instead
  of blocking the APK itself.
* The publish job also passes the built APK's exact size and SHA-256
  (computed from the same bytes it uploads). They are written into
  ``version.json`` (``apkSize`` / ``apkSha256``) and the release body
  (``apkSize:`` / ``apkSha256:`` lines, before the notes), so the app
  can verify the downloaded file byte-for-byte before install and
  refuse anything that does not match. A malformed checksum/size is
  a hard error here — publishing unverifiable metadata must fail the
  publish, never silently ship. When no checksum is supplied (old
  invocation), stale checksum keys are removed, never carried over.
* The marker pins the notes to one release: if it names a
  different version than the one being published, the notes are
  stale (the file was not updated for this bump) and are dropped
  with a warning at publish; ``--check`` fails the pull request
  first, where it is cheap to fix.
"""

import argparse
import json
import os
import re
import sys

MAX_NOTES_CHARS = 500
WHATS_NEW_MARKER = "What's new:"
_VERSION_LINE = re.compile(
    r"^\s*(?:version(?:Code|Name)|apk(?:Size|Sha256|"
    r"Arm64V8a(?:Size|Sha256)|ArmeabiV7a(?:Size|Sha256)))\s*:",
    re.IGNORECASE,
)

# ABI splits (v3.29): variant key -> (release-body prefix, asset name).
# The universal APK keeps the historical top-level fields and asset
# name, so already-installed copies keep updating exactly as before;
# each split carries its OWN size + SHA-256 beside it. A variant is
# all-or-nothing: half-verifiable metadata must never ship.
APK_VARIANTS = {
    "arm64-v8a": ("apkArm64V8a", "music-downloader-arm64-v8a.apk"),
    "armeabi-v7a": ("apkArmeabiV7a", "music-downloader-armeabi-v7a.apk"),
}
_SHA256 = re.compile(r"^[0-9a-f]{64}$")
_VERSION_MARKER = re.compile(r"^\s*#\s*version:\s*(\S+)\s*$", re.IGNORECASE | re.MULTILINE)


def sanitize(raw, cap=True):
    """Clean raw release-notes text for display in the update prompt."""
    if not raw:
        return ""
    text = raw.lstrip("\ufeff").replace("\r\n", "\n").replace("\r", "\n")
    kept = []
    for line in text.split("\n"):
        if line.lstrip().startswith("#"):
            continue
        if _VERSION_LINE.match(line):
            continue
        line = "".join(
            " " if ch == "\t" else ch
            for ch in line
            if ch == "\t" or (ord(ch) >= 32 and ord(ch) != 127)
        ).rstrip()
        kept.append(line)
    # Collapse runs of blank lines to one, then trim the ends.
    text = re.sub(r"\n{3,}", "\n\n", "\n".join(kept)).strip()
    if cap and len(text) > MAX_NOTES_CHARS:
        cut = text[: MAX_NOTES_CHARS - 1]
        if " " in cut:
            cut = cut.rsplit(" ", 1)[0]
        text = cut.rstrip() + "\u2026"
    return text


def version_marker(raw):
    """The ``# version: X.Y`` marker in the source, or None."""
    match = _VERSION_MARKER.search(raw or "")
    return match.group(1) if match else None


def load_notes(path, expected_version=None):
    """Sanitised notes from ``path``; empty when missing/unreadable,
    or when the version marker names a different release (stale)."""
    try:
        with open(path, encoding="utf-8") as f:
            raw = f.read()
    except (OSError, UnicodeDecodeError) as e:
        print(f"::warning::No usable release notes at {path} ({e}); "
              "publishing without a what's-new section.")
        return ""
    marker = version_marker(raw)
    if expected_version and not marker:
        print(f"::warning::{path} has no '# version:' marker; "
              "the marker is required, so publishing without a "
              "what's-new section.")
        return ""
    if marker and expected_version and marker != expected_version:
        print(f"::warning::{path} is marked for version {marker}, not "
              f"{expected_version}; treating its notes as stale and "
              "publishing without a what's-new section.")
        return ""
    return sanitize(raw)


def clean_apk_metadata(apk_sha256, apk_size):
    """Validate the published APK checksum/size pair.

    Returns (sha256_hex, size_int), or (None, None) when neither was
    supplied. Raises ValueError when exactly one is supplied or
    either is malformed: half-verifiable metadata must never ship.
    """
    sha = (apk_sha256 or "").strip().lower()
    if sha.startswith("sha256:"):
        sha = sha[len("sha256:"):].strip()
    size_text = "" if apk_size is None else str(apk_size).strip()
    if not sha and not size_text:
        return None, None
    if not _SHA256.match(sha):
        raise ValueError(f"bad apkSha256 {apk_sha256!r}: want 64 hex chars")
    try:
        size = int(size_text)
    except ValueError:
        raise ValueError(f"bad apkSize {apk_size!r}: want a byte count")
    if size <= 0:
        raise ValueError(f"bad apkSize {apk_size!r}: must be positive")
    return sha, size


def clean_apk_variants(variants):
    """Validate {abi: (sha256, size)} split metadata.

    Returns {abi: (sha256_hex, size_int)} in APK_VARIANTS order,
    or {} when no variants were supplied. Raises ValueError on an
    unknown ABI or malformed pair (via clean_apk_metadata)."""
    if not variants:
        return {}
    cleaned = {}
    for abi in APK_VARIANTS:
        if abi not in variants:
            continue
        sha, size = clean_apk_metadata(*variants[abi])
        if sha is None:
            raise ValueError(f"missing checksum/size for {abi}")
        cleaned[abi] = (sha, size)
    unknown = set(variants) - set(APK_VARIANTS)
    if unknown:
        raise ValueError(f"unknown APK variant(s): {sorted(unknown)}")
    return cleaned


def release_body(version_code, version_name, notes,
                 apk_sha256=None, apk_size=None, apk_variants=None):
    """GitHub release body. The version and checksum lines come
    first, before any notes, so the app's fallback parser always
    reads the real version/checksum even if the notes mention
    numbers (sanitising also strips spoof lines from notes)."""
    sha, size = clean_apk_metadata(apk_sha256, apk_size)
    variants = clean_apk_variants(apk_variants)
    lines = [
        "Debug APK built automatically from the main branch.",
        f"versionCode: {version_code} / versionName: {version_name}",
    ]
    if sha:
        lines += [f"apkSize: {size}", f"apkSha256: {sha}"]
    for abi, (vsha, vsize) in variants.items():
        prefix = APK_VARIANTS[abi][0]
        lines += [f"{prefix}Size: {vsize}",
                  f"{prefix}Sha256: {vsha}"]
    lines.append("")
    if notes:
        lines += [WHATS_NEW_MARKER, notes, ""]
    lines.append(
        "Download the APK below, allow 'Install unknown apps' for your "
        "browser when asked, then open the APK to install. No account, "
        "no ads, no server \u2014 your music stays on your phone."
    )
    return "\n".join(lines) + "\n"


def apply_version_json(path, apk_url, version_code, version_name, notes,
                       apk_sha256=None, apk_size=None, apk_variants=None):
    """apk_variants: {abi: (url, sha256, size)} split entries (v3.29),
    written under "apks" beside the universal top-level fields.
    Older apps ignore the extra key; when no variants are supplied
    a stale "apks" from a previous release is removed, never
    carried over."""
    """Write version.json with the generated notes (or no notes key).

    Unknown existing keys are preserved for backward compatibility;
    a stale ``notes`` value from the previous version never survives
    a release that has no notes of its own.
    """
    try:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        if not isinstance(data, dict):
            data = {}
    except (OSError, ValueError):
        data = {}
    sha, size = clean_apk_metadata(apk_sha256, apk_size)
    variant_meta = {}
    if apk_variants:
        pairs = {abi: (v[1], v[2]) for abi, v in apk_variants.items()}
        for abi, (vsha, vsize) in clean_apk_variants(pairs).items():
            url = str(apk_variants[abi][0]).strip()
            asset = APK_VARIANTS[abi][1]
            if not url.startswith("https://") or \
                    not url.endswith("/" + asset):
                raise ValueError(
                    f"bad {abi} apkUrl {url!r}: want https .../{asset}")
            variant_meta[abi] = {
                "apkUrl": url, "apkSize": vsize, "apkSha256": vsha,
            }
    data["apkUrl"] = apk_url
    data["versionCode"] = int(version_code)
    data["versionName"] = version_name
    if sha:
        data["apkSize"] = size
        data["apkSha256"] = sha
    else:
        # Never let a previous release's checksum ride along.
        data.pop("apkSize", None)
        data.pop("apkSha256", None)
    if variant_meta:
        # Universal entry mirrors the top-level fields so a reader
        # can treat every variant the same way.
        apks = {}
        if sha:
            apks["universal"] = {
                "apkUrl": apk_url, "apkSize": size, "apkSha256": sha,
            }
        apks.update(variant_meta)
        data["apks"] = apks
    else:
        data.pop("apks", None)
    if notes:
        data["notes"] = notes
    else:
        data.pop("notes", None)
    ordered = {
        k: data[k]
        for k in ("apkUrl", "versionCode", "versionName",
                  "apkSize", "apkSha256", "apks", "notes")
        if k in data
    }
    ordered.update({k: v for k, v in data.items() if k not in ordered})
    with open(path, "w", encoding="utf-8") as f:
        json.dump(ordered, f, separators=(",", ":"), ensure_ascii=False)
        f.write("\n")
    return ordered


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", default="release-notes.txt",
                        help="notes source file (default: %(default)s)")
    parser.add_argument("--check", action="store_true",
                        help="validate the source file and exit")
    parser.add_argument("--gradle", default="app/build.gradle.kts",
                        help="gradle file for the marker check")
    parser.add_argument("--version-json", default="version.json",
                        help="published version.json for the "
                             "early bump gate (v3.96)")
    parser.add_argument("--event", default=os.environ.get(
                        "GITHUB_EVENT_NAME", ""),
                        help="CI event name for the bump gate")
    parser.add_argument("--write-notes", metavar="OUT",
                        help="write sanitised notes to OUT")
    parser.add_argument("--write-release-body", metavar="OUT",
                        help="write the GitHub release body to OUT")
    parser.add_argument("--version-code")
    parser.add_argument("--version-name")
    parser.add_argument("--apk-sha256")
    parser.add_argument("--apk-size")
    parser.add_argument("--apk-arm64-v8a-sha256")
    parser.add_argument("--apk-arm64-v8a-size")
    parser.add_argument("--apk-armeabi-v7a-sha256")
    parser.add_argument("--apk-armeabi-v7a-size")
    parser.add_argument("--apply-version-json", action="store_true",
                        help="update ./version.json from VC/VN/APK_URL/"
                             "NOTES_FILE environment variables")
    args = parser.parse_args(argv)

    if args.check:
        try:
            with open(args.source, encoding="utf-8") as f:
                raw = f.read()
        except FileNotFoundError:
            print(f"::error::{args.source} not found: the "
                  "what's-new notes and their '# version:' "
                  "marker are required for every release.")
            return 1
        except (OSError, UnicodeDecodeError) as e:
            print(f"::error::{args.source} is not readable UTF-8: {e}")
            return 1
        notes = sanitize(raw, cap=False)
        if not notes:
            print(f"::error::{args.source} has no what's-new "
                  "text. Write the notes for this release "
                  "(comment lines starting with # do not count).")
            return 1
        marker = version_marker(raw)
        if not marker:
            print(f"::error::{args.source} has no '# version: X.Y' "
                  "marker. The marker is required and must match "
                  "versionName in app/build.gradle.kts, so stale "
                  "notes can never ship with a new version.")
            return 1
        try:
            with open(args.gradle, encoding="utf-8") as f:
                gradle = f.read()
            names = re.findall(
                r"""(?m)^\s*versionName\s*=\s*["']([^"']+)["']\s*$""",
                gradle,
            )
        except OSError:
            names = []
        if len(names) != 1:
            print("::error::could not read exactly one versionName "
                  f"from {args.gradle} to check the "
                  "release-notes marker against.")
            return 1
        if names[0] != marker:
            print(f"::error::{args.source} is marked for version "
                  f"{marker} but app/build.gradle.kts is "
                  f"{names[0]}. Update the notes and the "
                  "'# version:' marker for this release.")
            return 1
        # Early bump gate (v3.96): a pull request must carry
        # a versionCode above the published version.json, so
        # a forgotten bump fails here in seconds instead of
        # late in update-proof. Main pushes may equal the
        # published code (the publish commit itself), but
        # then the name must match exactly. version.json is
        # never hand-edited in a PR.
        if not os.path.isfile(args.version_json):
            print(f"::error::{args.version_json} is missing; "
                  "the published version file must always exist "
                  "so the bump gate cannot be skipped.")
            return 1
        if True:
            codes = re.findall(
                r"(?m)^\s*versionCode\s*=\s*(\d+)\s*$", gradle)
            try:
                with open(args.version_json, encoding="utf-8") as f:
                    published = json.load(f)
                published_code = int(published["versionCode"])
                published_name = str(published["versionName"])
            except (OSError, ValueError, KeyError, TypeError) as e:
                print(f"::error::could not read published "
                      f"version from {args.version_json} ({e}).")
                return 1
            if len(codes) != 1:
                print("::error::could not read exactly one "
                      f"versionCode from {args.gradle} for the "
                      "early bump gate.")
                return 1
            candidate = int(codes[0])
            if args.event == "pull_request":
                # v3.97 jump gate: exactly one code step and
                # one minor name step (or a major bump), so a
                # typo cannot reorder every future update.
                def _ver(name):
                    parts = name.split(".")
                    return (int(parts[0]), int(parts[1])) \
                        if len(parts) == 2 and all(
                            p.isdigit() for p in parts) else None
                cand_ver = _ver(names[0])
                pub_ver = _ver(published_name)
                name_ok = cand_ver is not None and \
                    pub_ver is not None and (
                        (cand_ver[0] == pub_ver[0] and
                         cand_ver[1] == pub_ver[1] + 1) or
                        (cand_ver[0] == pub_ver[0] + 1 and
                         cand_ver[1] == 0))
                if candidate != published_code + 1 or not name_ok:
                    print(f"::error::version {candidate}/"
                          f"{names[0]} is not exactly one step "
                          f"above published {published_code}/"
                          f"{published_name}; bump by one.")
                    return 1
                if candidate <= published_code:
                    print(f"::error::versionCode {candidate} is "
                          f"not above published {published_code} "
                          f"({published_name}); bump the version "
                          "in this pull request.")
                    return 1
            elif candidate < published_code or (
                    candidate == published_code and
                    names[0] != published_name):
                print(f"::error::version {candidate}/{names[0]} "
                      f"does not match published "
                      f"{published_code}/{published_name}.")
                return 1
        if len(notes) > MAX_NOTES_CHARS:
            print(f"::error::{args.source} shows {len(notes)} characters; "
                  f"the update prompt cap is {MAX_NOTES_CHARS}. "
                  "Shorten it (comment lines starting with # do not count).")
            return 1
        print(f"{args.source}: version {marker}, {len(notes)} "
              f"characters of what's-new text "
              f"(cap {MAX_NOTES_CHARS}).")
        return 0

    if args.write_notes or args.write_release_body:
        notes = load_notes(args.source, expected_version=args.version_name)
        if args.write_notes:
            with open(args.write_notes, "w", encoding="utf-8") as f:
                f.write(notes)
        if args.write_release_body:
            if not args.version_code or not args.version_name:
                parser.error("--write-release-body needs "
                             "--version-code and --version-name")
            variants = {}
            if args.apk_arm64_v8a_sha256 or args.apk_arm64_v8a_size:
                variants["arm64-v8a"] = (args.apk_arm64_v8a_sha256,
                                         args.apk_arm64_v8a_size)
            if args.apk_armeabi_v7a_sha256 or args.apk_armeabi_v7a_size:
                variants["armeabi-v7a"] = (args.apk_armeabi_v7a_sha256,
                                           args.apk_armeabi_v7a_size)
            try:
                body = release_body(args.version_code, args.version_name,
                                    notes, args.apk_sha256, args.apk_size,
                                    variants or None)
            except ValueError as e:
                print(f"::error::{e}")
                return 1
            with open(args.write_release_body, "w", encoding="utf-8") as f:
                f.write(body)
        return 0

    if args.apply_version_json:
        notes = ""
        notes_file = os.environ.get("NOTES_FILE", "")
        if notes_file:
            try:
                with open(notes_file, encoding="utf-8") as f:
                    notes = sanitize(f.read())
            except (OSError, UnicodeDecodeError) as e:
                print(f"::warning::Could not read {notes_file} ({e}); "
                      "version.json will carry no notes.")
        variants = {}
        for abi, env in (("arm64-v8a", "APK_ARM64_V8A"),
                         ("armeabi-v7a", "APK_ARMEABI_V7A")):
            if os.environ.get(env + "_URL"):
                variants[abi] = (
                    os.environ[env + "_URL"],
                    os.environ.get(env + "_SHA256"),
                    os.environ.get(env + "_SIZE"),
                )
        try:
            apply_version_json(
                "version.json",
                os.environ["APK_URL"],
                os.environ["VC"],
                os.environ["VN"],
                notes,
                apk_sha256=os.environ.get("APK_SHA256"),
                apk_size=os.environ.get("APK_SIZE"),
                apk_variants=variants or None,
            )
        except ValueError as e:
            print(f"::error::{e}")
            return 1
        return 0

    parser.print_help()
    return 2


if __name__ == "__main__":
    sys.exit(main())
