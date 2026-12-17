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

    def test_no_marker_still_publishes(self):
        path = self.write_notes("- Unpinned")
        self.assertEqual("- Unpinned", rn.load_notes(path, "2.40"))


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


class CheckTest(unittest.TestCase):
    def test_check_passes_and_fails_over_cap(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "release-notes.txt")
            with open(path, "w", encoding="utf-8") as f:
                f.write("# comment\n- Short note\n")
            self.assertEqual(0, rn.main(["--check", "--source", path]))
            with open(path, "w", encoding="utf-8") as f:
                f.write("x" * (rn.MAX_NOTES_CHARS + 1))
            self.assertEqual(1, rn.main(["--check", "--source", path]))

    def test_check_missing_file_is_allowed(self):
        self.assertEqual(
            0, rn.main(["--check", "--source", "/nonexistent/notes.txt"]))


if __name__ == "__main__":
    unittest.main()
