import pathlib
import tempfile
import unittest

import suppress_guard


class SuppressGuardTest(unittest.TestCase):
    def make_tree(self, files):
        tmp = tempfile.TemporaryDirectory()
        root = pathlib.Path(tmp.name)
        for rel, text in files.items():
            path = root / rel
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        self.addCleanup(tmp.cleanup)
        return root

    def test_repo_itself_is_clean(self):
        self.assertEqual(suppress_guard.problems(), [])

    def test_new_suppression_fails(self):
        root = self.make_tree({
            "app/src/main/java/x/A.kt":
                '@SuppressLint("MissingPermission")\nfun a() {}',
            "app/src/main/res/values/strings.xml":
                "<resources/>",
        })
        issues = suppress_guard.problems(root)
        self.assertTrue(
            any("new suppression" in i for i in issues)
        )

    def test_comment_mention_is_not_counted(self):
        root = self.make_tree({
            "app/src/main/java/x/A.kt":
                '// never @SuppressLint("MissingPermission")\n'
                "fun a() {}",
            "app/src/main/res/values/strings.xml":
                "<resources/>",
        })
        issues = suppress_guard.problems(root)
        self.assertFalse(
            any("new suppression" in i for i in issues)
        )

    def test_tools_ignore_and_baseline_fail(self):
        root = self.make_tree({
            "app/src/main/res/layout/a.xml":
                '<View tools:ignore="ContentDescription"/>',
            "app/lint-baseline.xml": "<issues/>",
        })
        issues = suppress_guard.problems(root)
        self.assertTrue(any("tools:ignore" in i for i in issues))
        self.assertTrue(any("baseline" in i for i in issues))


if __name__ == "__main__":
    unittest.main()
