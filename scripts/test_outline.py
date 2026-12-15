# @file_purpose Unit tests for scripts/outline.py: ctags+comment outline (Python methods, shell functions, markdown, .def), --undocumented, doclet smoke test
# @keywords outline unittest ctags doclet javadoc undocumented shell python def markdown smoke test
import os, shutil, subprocess, sys, tempfile, unittest
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import outline

ROOT = outline.ROOT
SCHED = os.path.join(ROOT, "src", "lynxindex", "RequestScheduler.java")


def run_outline(*args):
    return subprocess.run([sys.executable, os.path.join(ROOT, "scripts", "outline.py"), *args],
                          capture_output=True, text=True, cwd=ROOT).stdout


class Tmp(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.dir)

    def write(self, name, text):
        p = os.path.join(self.dir, name)
        with open(p, "w") as f:
            f.write(text)
        return p


@unittest.skipIf(shutil.which("ctags") is None, "ctags not installed")
class CtagsOutlineTest(Tmp):
    def test_python_methods_are_shown_with_docstring(self):
        p = self.write("m.py", 'class A:\n    """Thing."""\n    def foo(self):\n        """Does foo. More."""\n        return 1\n\n    def bar(self):\n        return 2\n')
        out = run_outline(p)
        self.assertIn("def foo(self):  -- Does foo.", out)
        self.assertIn("def bar(self):  -- [no comment]", out)

    def test_shell_local_array_is_not_a_function_and_end_line_is_set(self):
        p = self.write("s.sh", '#!/bin/bash\n# Does x.\nfunction do_x() {\n    local arr=()\n    echo hi\n}\n\nnoc() {\n    :\n}\n')
        out = run_outline(p)
        self.assertNotIn("arr", out)
        self.assertRegex(out, r"3-6\s+function function do_x\(\)  -- # Does x\.")
        self.assertRegex(out, r"8-10\s+function noc\(\)  -- \[no comment\]")

    def test_markdown_headings_and_directory_walk(self):
        self.write("d.md", "# Title\n\n## Part\n")
        out = run_outline(self.dir)
        self.assertIn("chapter # Title", out)
        self.assertIn("section ## Part", out)

    def test_def_outline(self):
        p = self.write("x.def", 'group(search) {\n}\ncommand(find) {\n  description("Finds things. Really.")\n}\n')
        out = run_outline(p)
        self.assertIn("group search", out)
        self.assertIn("command find  -- Finds things.", out)

    def test_undocumented_filter(self):
        p = self.write("u.py", 'def a():\n    """Doc."""\n\ndef b():\n    pass\n')
        out = run_outline("--undocumented", p)
        self.assertIn("def b()", out)
        self.assertNotIn("def a()", out)

    def test_no_lines(self):
        p = self.write("n.py", 'def a():\n    pass\n')
        self.assertNotRegex(run_outline("--no-lines", p).splitlines()[1], r"\d")


@unittest.skipIf(shutil.which("javadoc") is None or shutil.which("javac") is None, "JDK not installed")
class DocletSmokeTest(unittest.TestCase):
    def test_request_scheduler_outline(self):
        out = run_outline(SCHED)
        self.assertNotIn("note:", out)
        self.assertIn("class RequestScheduler extends SchedulerBase implements AutoCloseable", out)
        self.assertRegex(out, r"- run\(Request r\)\s+-- \[no comment\]")
        self.assertIn("-- Shutdown --", out)
        self.assertLess(len(out), 4000)

    def test_undocumented_java(self):
        out = run_outline("--undocumented", "--no-lines", SCHED)
        self.assertIn("run(Request r)", out)
        self.assertNotIn("shutdown(ShutdownMode mode)", out)


if __name__ == "__main__":
    unittest.main()
