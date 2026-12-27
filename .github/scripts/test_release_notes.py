"""Unit tests for release_notes.py; run in CI on every pull request.

    python3 -m unittest discover -s .github/scripts -p 'test_*.py'
"""

import json
import os
import tempfile
import unittest

import release_notes as rn


class SanitizeTest(unittest.TestCase):
    def test_comments_and_blank_runs_removed(self):
        raw = "# heading\n\n\n- One\n   # indented comment\n- Two\n\n\n"
        self.assertEqual("- One\n- Two", rn.sanitize(raw))

    def test_control_chars_and_crlf_stripped(self):
        raw = "- One\x00\x07\r\n- Two\tthree\r- Four"
        self.assertEqual("- One\n- Two three\n- Four", rn.sanitize(raw))

    def test_version_spoof_lines_dropped(self):
        raw = "versionCode: 999\nversionName: 9.9\n- Real note"
        self.assertEqual("- Real note", rn.sanitize(raw))

    def test_checksum_spoof_lines_dropped(self):
        raw = ("apkSha256: " + "0" * 64 + "\napkSize: 1\n- Real note")
        self.assertEqual("- Real note", rn.sanitize(raw))

    def test_cap_truncates_at_word_boundary(self):
        notes = rn.sanitize("word " * 200)
        self.assertLessEqual(len(notes), rn.MAX_NOTES_CHARS)
        self.assertTrue(notes.endswith("\u2026"))

    def test_uncapped_keeps_full_length_for_check(self):
        notes = rn.sanitize("x" * 900, cap=False)
        self.assertEqual(900, len(notes))

    def test_empty_and_missing(self):
        self.assertEqual("", rn.sanitize(""))
        self.assertEqual("", rn.sanitize("# only comments\n"))
        self.assertEqual("", rn.load_notes("/nonexistent/release-notes.txt"))


class VersionMarkerTest(unittest.TestCase):
    def write_notes(self, text):
        fd, path = tempfile.mkstemp(suffix=".txt")
        with os.fdopen(fd, "w", encoding="utf-8") as f:
            f.write(text)
        self.addCleanup(os.unlink, path)
        return path

    def test_marker_parsed(self):
        self.assertEqual("2.40", rn.version_marker("# version: 2.40\n- x"))
        self.assertIsNone(rn.version_marker("- no marker"))

    def test_matching_marker_keeps_notes(self):
        path = self.write_notes("# version: 2.40\n- Fresh")
        self.assertEqual("- Fresh", rn.load_notes(path, "2.40"))

    def test_stale_marker_drops_notes(self):
        path = self.write_notes("# version: 2.39\n- Old news")
        self.assertEqual("", rn.load_notes(path, "2.40"))

    def test_no_marker_drops_notes_at_publish(self):
        # v3.70: the marker is required; unpinned notes are
        # treated as stale rather than shipped.
        path = self.write_notes("- Unpinned")
        self.assertEqual("", rn.load_notes(path, "2.40"))


class ReleaseBodyTest(unittest.TestCase):
    def test_version_first_then_whats_new(self):
        body = rn.release_body(43, "2.40", "- Faster")
        self.assertLess(body.index("versionCode: 43"),
                        body.index("What's new:"))
        self.assertIn("- Faster", body)
        self.assertIn("Download the APK below", body)

    def test_no_notes_no_section(self):
        body = rn.release_body(43, "2.40", "")
        self.assertNotIn("What's new:", body)
        self.assertIn("versionCode: 43 / versionName: 2.40", body)

    def test_checksum_lines_before_notes(self):
        sha = "a" * 64
        body = rn.release_body(59, "2.56", "- Safer updates", sha, 12345)
        self.assertIn("apkSize: 12345", body)
        self.assertIn("apkSha256: " + sha, body)
        self.assertLess(body.index("apkSha256:"), body.index("What's new:"))

    def test_bad_checksum_metadata_rejected(self):
        with self.assertRaises(ValueError):
            rn.release_body(59, "2.56", "", "not-hex", 12345)
        with self.assertRaises(ValueError):
            rn.release_body(59, "2.56", "", "a" * 64, None)
        with self.assertRaises(ValueError):
            rn.release_body(59, "2.56", "", "a" * 64, 0)


class ApplyVersionJsonTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.path = os.path.join(self.dir, "version.json")

    def write(self, data):
        with open(self.path, "w", encoding="utf-8") as f:
            json.dump(data, f)

    def read(self):
        with open(self.path, encoding="utf-8") as f:
            return json.load(f)

    def test_notes_added_and_unknown_keys_kept(self):
        self.write({"apkUrl": "old", "versionCode": 38,
                    "versionName": "2.35", "futureKey": True})
        rn.apply_version_json(self.path, "https://example.com/a.apk",
                              "43", "2.40", "- Faster")
        data = self.read()
        self.assertEqual(43, data["versionCode"])
        self.assertEqual("- Faster", data["notes"])
        self.assertTrue(data["futureKey"])
        self.assertEqual(
            ["apkUrl", "versionCode", "versionName", "notes", "futureKey"],
            list(data),
        )

    def test_stale_notes_removed_when_no_notes(self):
        self.write({"apkUrl": "old", "versionCode": 38,
                    "versionName": "2.35", "notes": "- Old news"})
        rn.apply_version_json(self.path, "https://example.com/a.apk",
                              43, "2.40", "")
        self.assertNotIn("notes", self.read())

    def test_checksum_metadata_written_and_ordered(self):
        sha = "b" * 64
        self.write({"apkUrl": "old", "versionCode": 38,
                    "versionName": "2.35", "futureKey": True})
        rn.apply_version_json(self.path, "https://example.com/a.apk",
                              59, "2.56", "- Safer", sha, "12345")
        data = self.read()
        self.assertEqual(12345, data["apkSize"])
        self.assertEqual(sha, data["apkSha256"])
        self.assertEqual(
            ["apkUrl", "versionCode", "versionName",
             "apkSize", "apkSha256", "notes", "futureKey"],
            list(data),
        )

    def test_stale_checksum_removed_when_not_supplied(self):
        self.write({"apkUrl": "old", "versionCode": 38,
                    "versionName": "2.35", "apkSize": 1,
                    "apkSha256": "c" * 64})
        rn.apply_version_json(self.path, "https://example.com/a.apk",
                              59, "2.56", "")
        data = self.read()
        self.assertNotIn("apkSize", data)
        self.assertNotIn("apkSha256", data)

    def test_bad_checksum_metadata_rejected(self):
        self.write({"apkUrl": "old", "versionCode": 38,
                    "versionName": "2.35"})
        with self.assertRaises(ValueError):
            rn.apply_version_json(self.path, "https://example.com/a.apk",
                                  59, "2.56", "", "xyz", 10)

    def test_corrupt_existing_file_replaced(self):
        with open(self.path, "w", encoding="utf-8") as f:
            f.write("not json")
        rn.apply_version_json(self.path, "https://example.com/a.apk",
                              43, "2.40", "- Faster")
        self.assertEqual("2.40", self.read()["versionName"])


class AbiVariantTest(unittest.TestCase):
    def variants(self):
        return {"arm64-v8a": ("b" * 64, 30000),
                "armeabi-v7a": ("c" * 64, 28000)}

    def test_split_spoof_lines_dropped(self):
        raw = ("apkArm64V8aSha256: " + "0" * 64 +
               "\napkArmeabiV7aSize: 1\n- Real note")
        self.assertEqual("- Real note", rn.sanitize(raw))

    def test_release_body_split_lines_before_notes(self):
        body = rn.release_body(132, "3.29", "- Smaller", "a" * 64,
                               53000, self.variants())
        self.assertIn("apkSize: 53000", body)
        self.assertIn("apkArm64V8aSize: 30000", body)
        self.assertIn("apkArm64V8aSha256: " + "b" * 64, body)
        self.assertIn("apkArmeabiV7aSize: 28000", body)
        self.assertIn("apkArmeabiV7aSha256: " + "c" * 64, body)
        self.assertLess(body.index("apkArmeabiV7aSha256:"),
                        body.index("What's new:"))

    def test_bad_variant_metadata_rejected(self):
        with self.assertRaises(ValueError):
            rn.release_body(132, "3.29", "", "a" * 64, 1,
                            {"x86_64": ("b" * 64, 10)})
        with self.assertRaises(ValueError):
            rn.release_body(132, "3.29", "", "a" * 64, 1,
                            {"arm64-v8a": ("xyz", 10)})
        with self.assertRaises(ValueError):
            rn.release_body(132, "3.29", "", "a" * 64, 1,
                            {"arm64-v8a": (None, None)})

    def test_version_json_apks_written_and_stale_removed(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "version.json")
            base = "https://github.com/OfferPk/music-downloader/" \
                "releases/download/latest/"
            rn.apply_version_json(
                path, base + "music-downloader-debug.apk",
                132, "3.29", "- Smaller", "a" * 64, 53000,
                {"arm64-v8a": (base + "music-downloader-arm64-v8a.apk",
                               "b" * 64, 30000),
                 "armeabi-v7a": (
                     base + "music-downloader-armeabi-v7a.apk",
                     "c" * 64, 28000)})
            with open(path, encoding="utf-8") as f:
                data = json.load(f)
            self.assertEqual(53000, data["apkSize"])
            self.assertEqual(53000, data["apks"]["universal"]["apkSize"])
            self.assertEqual(30000, data["apks"]["arm64-v8a"]["apkSize"])
            self.assertEqual("b" * 64,
                             data["apks"]["arm64-v8a"]["apkSha256"])
            self.assertEqual(28000,
                             data["apks"]["armeabi-v7a"]["apkSize"])
            self.assertEqual(
                ["apkUrl", "versionCode", "versionName", "apkSize",
                 "apkSha256", "apks", "notes"], list(data))
            # No variants next time: stale apks must not survive.
            rn.apply_version_json(
                path, base + "music-downloader-debug.apk",
                133, "3.30", "", "d" * 64, 54000)
            with open(path, encoding="utf-8") as f:
                self.assertNotIn("apks", json.load(f))

    def test_variant_url_must_name_its_own_asset(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "version.json")
            with self.assertRaises(ValueError):
                rn.apply_version_json(
                    path, "https://example.com/a.apk", 132, "3.29",
                    "", "a" * 64, 53000,
                    {"arm64-v8a": (
                        "https://example.com/"
                        "music-downloader-armeabi-v7a.apk",
                        "b" * 64, 30000)})


class CheckTest(unittest.TestCase):
    def run_check(self, d, notes_text, version_name="2.40",
                  version_code=43, published_code=42,
                  published_name="2.39", event="pull_request"):
        path = os.path.join(d, "release-notes.txt")
        gradle = os.path.join(d, "build.gradle.kts")
        version_json = os.path.join(d, "version.json")
        if notes_text is not None:
            with open(path, "w", encoding="utf-8") as f:
                f.write(notes_text)
        with open(gradle, "w", encoding="utf-8") as f:
            f.write(f"versionCode = {version_code}\n")
            f.write(f'versionName = "{version_name}"\n')
        with open(version_json, "w", encoding="utf-8") as f:
            json.dump({"versionCode": published_code,
                       "versionName": published_name}, f)
        return rn.main(
            ["--check", "--source", path, "--gradle", gradle,
             "--version-json", version_json, "--event", event])

    def test_check_passes_with_matching_marker(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                0, self.run_check(d, "# version: 2.40\n- Short note\n"))

    def test_check_fails_over_cap(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1,
                self.run_check(
                    d,
                    "# version: 2.40\n"
                    + "x" * (rn.MAX_NOTES_CHARS + 1)))

    def test_check_missing_file_fails(self):
        # v3.70: notes + marker are required every release.
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(1, self.run_check(d, None))

    def test_check_missing_marker_fails(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1, self.run_check(d, "- Short note\n"))

    def test_check_stale_marker_fails(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1,
                self.run_check(d, "# version: 2.39\n- Old news\n"))

    def test_check_pr_without_bump_fails_early(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1, self.run_check(
                    d, "# version: 2.40\n- Short note\n",
                    version_code=42))

    def test_check_main_equal_published_passes(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                0, self.run_check(
                    d, "# version: 2.40\n- Short note\n",
                    version_code=42, published_name="2.40",
                    event="push"))

    def test_check_pr_jump_bump_fails(self):
        # v3.97: exactly one code/name step, never a jump.
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1, self.run_check(
                    d, "# version: 2.40\n- Short note\n",
                    version_code=45))
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1, self.run_check(
                    d, "# version: 9.99\n- Short note\n",
                    version_name="9.99"))

    def test_check_missing_version_json_fails(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "release-notes.txt")
            gradle = os.path.join(d, "build.gradle.kts")
            with open(path, "w", encoding="utf-8") as f:
                f.write("# version: 2.40\n- Short note\n")
            with open(gradle, "w", encoding="utf-8") as f:
                f.write('versionCode = 43\nversionName = "2.40"\n')
            self.assertEqual(1, rn.main(
                ["--check", "--source", path, "--gradle", gradle,
                 "--version-json", os.path.join(d, "nope.json"),
                 "--event", "pull_request"]))

    def test_check_empty_notes_fail(self):
        with tempfile.TemporaryDirectory() as d:
            self.assertEqual(
                1, self.run_check(d, "# version: 2.40\n"))


if __name__ == "__main__":
    unittest.main()
