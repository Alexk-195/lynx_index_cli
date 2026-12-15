# @file_purpose Unit tests for scripts/check_doc_links.py: GitHub slugs, relative links, anchors, code and external links ignored, excluded folders
# @keywords unittest link checker markdown anchors slug code blocks inline code excluded folders
import os, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check_doc_links as c


class CheckDocLinksTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = self.tmp.name

    def tearDown(self):
        c.anchors_of.__defaults__[0].clear()
        self.tmp.cleanup()

    def write(self, name, text):
        p = os.path.join(self.dir, name)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w", encoding="utf-8") as f:
            f.write(text)
        return p

    def test_slug(self):
        self.assertEqual(c.slug("Hello, World!"), "hello-world")
        self.assertEqual(c.slug("The `run.sh` script (v2)"), "the-runsh-script-v2")
        self.assertEqual(c.slug("A [link](x.md) here"), "a-link-here")
        self.assertEqual(c.slug("snake_case and a-b"), "snake_case-and-a-b")

    def test_valid_links_and_anchors(self):
        self.write("b.md", "# Title\n\n## Second part\n\n## Second part\n")
        a = self.write("a.md", "[x](b.md) [y](b.md#second-part) [z](b.md#second-part-1) [s](#own)\n\n## Own\n")
        self.assertEqual(c.check_file(a), [])

    def test_broken_file_and_anchor(self):
        self.write("b.md", "# Title\n")
        a = self.write("a.md", "[x](missing.md)\n[y](b.md#nope)\n[z](#nope)\n")
        self.assertEqual([p[2] for p in c.check_file(a)], ["file not found", "anchor not found", "anchor not found"])

    def test_external_code_ignored(self):
        a = self.write("a.md", "[w](https://x.org/a.md) [m](mailto:a@b.c)\n`[i](gone.md)`\n```\n[c](gone.md)\n```\n")
        self.assertEqual(c.check_file(a), [])

    def test_directory_target_and_title(self):
        self.write("sub/x.txt", "x")
        a = self.write("a.md", '[d](sub/) [t](sub/x.txt "Title")\n')
        self.assertEqual(c.check_file(a), [])

    def test_excluded(self):
        self.assertTrue(c.is_excluded("tickets/done/x.md"))
        self.assertTrue(c.is_excluded("docs/history"))
        self.assertFalse(c.is_excluded("docs/manual/README.md"))
        self.assertFalse(c.is_excluded("tickets/open/x.md"))


if __name__ == "__main__":
    unittest.main()
