# @file_purpose Unit tests for scripts/build_context.py: optional important files and a missing tickets folder do not fail context.py
# @keywords unittest context important files optional MEMORIES tickets missing folder exit code
import contextlib, io, os, sys, unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)
from scripts.build_context import Context  # noqa: E402


class BuildContextTest(unittest.TestCase):
    def setUp(self):
        self.old = os.getcwd()
        os.chdir(ROOT)

    def tearDown(self):
        os.chdir(self.old)

    def run_important(self, files, optional):
        ctx = Context()
        ctx.important_files = files
        ctx.optional_files = optional
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            rc = ctx.list_important_files()
        return rc, buf.getvalue()

    def test_missing_required_file_fails(self):
        rc, out = self.run_important(["README.md", "NO_SUCH_FILE.md"], [])
        self.assertEqual(1, rc)
        self.assertIn("NO_SUCH_FILE.md is missing", out)

    def test_missing_optional_file_is_listed_and_passes(self):
        rc, out = self.run_important(["README.md", "NO_SUCH_FILE.md"], ["NO_SUCH_FILE.md"])
        self.assertEqual(0, rc)
        self.assertIn("NO_SUCH_FILE.md: not present", out)

    def test_missing_tickets_folder_is_skipped_without_hint(self):
        ctx = Context()
        ctx.ticket_dir = os.path.join(ROOT, "no_such_tickets_dir")
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            ctx.print_tickets_by_folder("Open tickets", "open")
        self.assertIn("no", buf.getvalue().lower())
        self.assertEqual([], ctx.hints)


if __name__ == "__main__":
    unittest.main()
