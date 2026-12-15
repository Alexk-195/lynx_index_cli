# @file_purpose Regression tests of ./run.sh (ticket 3150 safety net): help, classpath, unknown command, check-package failure; golden files in scripts/fixtures/run_sh; no build, no Meilisearch
# @keywords run.sh regression golden help classpath unknown command check-package licence missing tarball jar unittest size hygiene ticket 3151 3150
"""Run with: python3 -m unittest scripts/test_run_sh.py   (stdlib only, offline, a few seconds; not run by ./run.sh test).

Runs against the run.sh of the checkout this file lives in. Never builds or deletes anything of the checkout: check-package
is run on synthetic archives in a temp dir. Golden files: scripts/fixtures/run_sh/. To refresh them after an intended change:
RUN_SH_UPDATE_GOLDEN=1 python3 -m unittest scripts/test_run_sh.py
Package listings of dist/ for before/after comparison are recorded by scripts/dist_listing.sh (needs ./run.sh package; worktree only).
The size check (run.sh < 10 KB) is always on since the split of ticket 3150 is finished.
"""
import glob, io, os, re, subprocess, tarfile, tempfile, unittest, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
FIX = os.path.join(HERE, "fixtures", "run_sh")
RED = "\033[0;31m"


def run_sh(*args, cwd=ROOT, script=None):
    """Runs run.sh (as ./run.sh from the repo root by default); returns (exit code, stdout+stderr merged)."""
    cmd = [script or "./run.sh", *args]
    p = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=120)
    return p.returncode, p.stdout


def read_golden(name):
    with open(os.path.join(FIX, name)) as f:
        return f.read()


def golden(name, actual):
    path = os.path.join(FIX, name)
    if os.environ.get("RUN_SH_UPDATE_GOLDEN"):
        with open(path, "w") as f:
            f.write(actual)
    return read_golden(name)


class RunShTest(unittest.TestCase):
    def test_help_matches_golden(self):
        for arg in ("help", "--help"):
            code, out = run_sh(arg)
            self.assertEqual(code, 0)
            self.assertEqual(out, golden("help.txt", out) if arg == "help" else read_golden("help.txt"))

    def test_no_argument_prints_help_exit_0(self):
        code, out = run_sh()
        self.assertEqual(code, 0)
        self.assertEqual(out, read_golden("help.txt"))

    def test_unknown_command_exit_1_and_message(self):
        code, out = run_sh("nosuchcommand")
        self.assertEqual(code, 1)
        self.assertEqual(out, golden("unknown_command.txt", out))
        self.assertTrue(out.startswith(RED + "Unknown command: nosuchcommand"))

    def _classpath(self, **kw):
        code, out = run_sh("classpath", **kw)
        self.assertEqual(code, 0)
        self.assertEqual(out.count("\n"), 1, "classpath must be exactly one line")
        return out.rstrip("\n")

    def test_classpath_single_line_matches_golden(self):
        entries = self._classpath().replace(ROOT, "<ROOT>").split(":")
        text = "\n".join(entries) + "\n"
        self.assertEqual(text, golden("classpath.txt", text))

    def test_classpath_independent_of_cwd(self):
        base = self._classpath()
        self.assertEqual(self._classpath(cwd="/", script=os.path.join(ROOT, "run.sh")), base)
        self.assertEqual(self._classpath(cwd=HERE, script=os.path.join(ROOT, "run.sh")), base)

    # ---- check-package on synthetic archives -------------------------------------------------------------------------

    def _write_archives(self, tmp, contents):
        """contents: {archive entry: source file path or None (empty file)} -> (tarball, jar) paths."""
        tarball, jar = os.path.join(tmp, "p.tar.gz"), os.path.join(tmp, "p.jar")
        with tarfile.open(tarball, "w:gz") as t, zipfile.ZipFile(jar, "w") as z:
            for (kind, entry), src in contents.items():
                data = b""
                if src:
                    with open(src, "rb") as f:
                        data = f.read()
                if kind == "tar":
                    ti = tarfile.TarInfo(entry)
                    ti.size = len(data)
                    t.addfile(ti, io.BytesIO(data))
                else:
                    z.writestr(entry, data)
        return tarball, jar

    def _complete_package(self, tmp):
        """Builds a complete synthetic package: an empty one is checked first and its complaints tell which entries and
        sources are expected ('<kind>: <entry> differs from <source> (or is missing or empty)')."""
        tarball, jar = self._write_archives(tmp, {("tar", "dummy"): None, ("jar", "dummy"): None})  # unzip -Z1 fails on an empty zip
        code, out = run_sh("check-package", tarball, jar)
        self.assertEqual(code, 1)
        contents = {}
        for kind, entry, src in re.findall(r"^  (tarball|jar): (\S+) differs from (\S+) \(or is missing", out, re.M):
            contents[("tar" if kind == "tarball" else "jar", entry)] = src
        self.assertGreater(len(contents), 10, out)
        return contents

    def test_check_package_unreadable_tarball(self):
        code, out = run_sh("check-package", "/nonexistent/x.tar.gz", "/nonexistent/x.jar")
        self.assertEqual(code, 1)
        self.assertTrue(out.rstrip("\n").endswith(RED + "Package check: cannot list /nonexistent/x.tar.gz\033[0m"), out)

    def test_check_package_complete_passes_and_missing_licence_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            contents = self._complete_package(tmp)
            tarball, jar = self._write_archives(tmp, contents)
            code, out = run_sh("check-package", tarball, jar)
            self.assertEqual(code, 0, out)
            self.assertIn("Package check passed: LICENSE, THIRD_PARTY_NOTICES.md,", out)
            # remove one third-party licence file from the tarball (temp archive only, repository files are never touched)
            victim = next(k for k in contents if k[0] == "tar" and "/third-party/" in k[1])
            broken = {k: v for k, v in contents.items() if k != victim}
            tarball2, jar2 = self._write_archives(tmp, broken)
            code, out = run_sh("check-package", tarball2, jar2)
            self.assertEqual(code, 1)
            plain = re.sub(r"\x1b\[[0-9;]*m", "", out)
            self.assertIn("Package check FAILED: 2 problem(s):\n", plain)
            self.assertIn("  tarball: %s\n" % victim[1], plain)
            self.assertIn("Fix the file or the list in scripts/lib/third_party_files.txt, then run ./run.sh package again.", plain)

    # ---- package-local validation (no build: all of these fail before ./run.sh package would start) -------------------------

    def _package_local(self, *args, cwd=ROOT, env=None):
        e = dict(os.environ, **(env or {}))
        p = subprocess.run(["./run.sh", "package-local", *args] if cwd == ROOT else [os.path.join(ROOT, "run.sh"), "package-local", *args],
                           cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=120, env=e)
        return p.returncode, p.stdout

    def test_package_local_validation_fails_before_build(self):
        with tempfile.TemporaryDirectory() as rel:
            env = {"LYNX_RELEASE_DIR": rel}
            usage = "Usage: ./run.sh package-local <version>   (e.g. ./run.sh package-local 1.8.0)\n"
            self.assertEqual(self._package_local(env=env), (1, usage))
            self.assertEqual(self._package_local("1.8.0", "1.8.1", env=env), (1, usage))
            for bad in ("1.8", "v1.8.0"):
                self.assertEqual(self._package_local(bad, env=env), (1, "Invalid version '%s': expected x.y.z (e.g. 1.8.0)\n" % bad))
            with open(os.path.join(ROOT, "src", "lynxindex", "LynxIndexCLI.java")) as f:
                current = re.search(r'VERSION = "([^"]*)"', f.read()).group(1)
            self.assertNotEqual(current, "1.2.3")
            self.assertEqual(self._package_local("1.2.3", env=env),
                             (1, "Version mismatch: requested 1.2.3 but src/lynxindex/LynxIndexCLI.java has %s. Bump the version first.\n" % current))
            # works from any cwd
            self.assertEqual(self._package_local("1.8", cwd="/", env=env), (1, "Invalid version '1.8': expected x.y.z (e.g. 1.8.0)\n"))
            self.assertEqual(os.listdir(rel), [])

    def test_check_package_structure_on_synthetic_jar(self):
        good = ("Manifest-Version: 1.0\r\nMain-Class: lynxindex.LynxIndexCLI\r\nImplementation-Version: 1.2.3\r\n"
                "Enable-Native-Access: ALL-UNNAMED\r\nBuild-Revision: abc\r\nBuild-Date: 2026-01-01\r\n")
        lib = os.path.join(HERE, "lib", "run_package_checks.sh")

        def check(manifest, extra_entries=(), scripts=("lynx-index.sh",)):
            with tempfile.TemporaryDirectory() as tmp:
                dist = os.path.join(tmp, "dist")
                os.mkdir(dist)
                for name in scripts:
                    open(os.path.join(dist, name), "w").close()
                jar = os.path.join(dist, "lynx-index.jar")
                with zipfile.ZipFile(jar, "w") as z:
                    z.writestr("META-INF/MANIFEST.MF", manifest)
                    for e in extra_entries:
                        z.writestr(e, "x")
                p = subprocess.run(["bash", "-c", 'source "$1"; check_package_structure "$2" "$3" 1.2.3', "x", lib, jar, dist],
                                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=dict(os.environ, PROJECT_ROOT=ROOT))
                return p.returncode, p.stdout
        self.assertEqual(check(good), (0, ""))
        self.assertEqual(check(good.replace("Main-Class", "X-Class")), (1, "Manifest has no Main-Class lynxindex.LynxIndexCLI\n"))
        self.assertEqual(check(good.replace("1.2.3", "9.9.9")), (1, "Manifest Implementation-Version '9.9.9' differs from 1.2.3\n"))
        self.assertEqual(check(good.replace("Enable-Native-Access", "X")), (1, "Manifest lacks Enable-Native-Access: ALL-UNNAMED\n"))
        self.assertEqual(check(good.replace("Build-Date", "X")), (1, "Manifest lacks Build-Revision or Build-Date\n"))
        self.assertEqual(check(good, ("a/FooTest.class",)), (1, "a/FooTest.class\nJar contains test classes (listed above)\n"))
        self.assertEqual(check(good, ("org/junit/A.class",))[0], 1)
        self.assertEqual(check(good, scripts=("lynx-index.sh", "other.sh")),
                         (1, "dist/ must hold lynx-index.sh as its only .sh, found: dist/lynx-index.sh dist/other.sh\n"))
        self.assertEqual(check(good, scripts=()), (1, "dist/ must hold lynx-index.sh as its only .sh, found: none\n"))

    def test_package_local_listed_in_help(self):
        out = read_golden("help.txt")
        self.assertIn("package-local <version>", out)
        self.assertIn("LYNX_RELEASE_DIR", out)

    # ---- hygiene (ticket 3150) -----------------------------------------------------

    def test_split_scripts_have_file_purpose_and_no_set_e(self):
        files = glob.glob(os.path.join(HERE, "run_*.sh")) + glob.glob(os.path.join(HERE, "lib", "*.sh"))
        for path in files:
            with open(path) as f:
                text = f.read()
            self.assertRegex(text, r"@file_purpose", path)
            if os.path.basename(path) == "run_package_local.sh":
                self.assertRegex(text, r"(?m)^set -euo pipefail$", "documented exception: keeps set -euo pipefail")
                continue
            for line in text.splitlines():
                if line.lstrip().startswith("#"):
                    continue
                self.assertNotRegex(line, r"^\s*set\s+-\w*[eu]", "%s: no set -e/-u in split scripts: %s" % (path, line))

    def test_run_sh_smaller_than_10kb(self):
        self.assertLess(os.path.getsize(os.path.join(ROOT, "run.sh")), 10 * 1024)

    def test_no_script_above_9kb(self):
        for path in glob.glob(os.path.join(HERE, "run_*.sh")) + glob.glob(os.path.join(HERE, "lib", "*.sh")):
            self.assertLess(os.path.getsize(path), 9.5 * 1024, path)


class JtlPinAndTagTest(unittest.TestCase):
    """Ticket 3300: JTL pin checkout and the release tag helper, on throw-away git repos (offline)."""

    @staticmethod
    def git(cwd, *args):
        env = dict(os.environ, GIT_AUTHOR_NAME="t", GIT_AUTHOR_EMAIL="t@t", GIT_COMMITTER_NAME="t", GIT_COMMITTER_EMAIL="t@t")
        p = subprocess.run(["git", *args], cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, env=env)
        return p.stdout.strip()

    def sh(self, script, *args, env=None):
        p = subprocess.run([os.path.join(HERE, script), *args], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                           env=dict(os.environ, **(env or {})), timeout=60)
        return p.returncode, p.stdout

    def test_repo_pin_file_is_a_full_hash(self):
        with open(os.path.join(ROOT, "external", "jtl.pin")) as f:
            self.assertRegex(f.read().strip(), r"^[0-9a-f]{40}$")

    def test_jtl_checkout_uses_pinned_commit_not_head(self):
        with tempfile.TemporaryDirectory() as d:
            up = os.path.join(d, "up"); os.mkdir(up)
            self.git(up, "init", "-q")
            open(os.path.join(up, "a"), "w").write("1")
            self.git(up, "add", "a"); self.git(up, "commit", "-qm", "one")
            pin = self.git(up, "rev-parse", "HEAD")
            open(os.path.join(up, "a"), "w").write("2")
            self.git(up, "commit", "-qam", "two")
            pinfile = os.path.join(d, "jtl.pin")
            open(pinfile, "w").write("# comment\n%s\n" % pin)
            env = {"JTL_REPO_URL": up, "JTL_PIN_FILE": pinfile}
            target = os.path.join(d, "jtl")
            rc, out = self.sh("jtl_checkout.sh", target, env=env)
            self.assertEqual(rc, 0, out)
            self.assertEqual(self.git(target, "rev-parse", "HEAD"), pin)
            rc, out = self.sh("jtl_checkout.sh", target, env=env)  # existing clone at the pin
            self.assertEqual((rc, "pinned commit" in out), (0, True), out)
            self.git(target, "checkout", "-q", "master" if self.git(target, "branch", "--list", "master") else "main")
            rc, out = self.sh("jtl_checkout.sh", target, env=env)  # drifted clone: warns, does not touch
            self.assertEqual(rc, 0); self.assertIn("WARNING", out)

    def test_jtl_checkout_rejects_bad_pin(self):
        with tempfile.TemporaryDirectory() as d:
            pinfile = os.path.join(d, "jtl.pin")
            open(pinfile, "w").write("main\n")
            rc, out = self.sh("jtl_checkout.sh", os.path.join(d, "jtl"), env={"JTL_PIN_FILE": pinfile})
            self.assertEqual(rc, 1); self.assertIn("40-hex", out)

    def test_tag_release_creates_annotated_local_tag_and_prints_push_command(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "src", "lynxindex"))
            open(os.path.join(d, "src", "lynxindex", "LynxIndexCLI.java"), "w").write('x\n    public static final String VERSION = "1.2.3";\n')
            self.git(d, "init", "-q"); self.git(d, "add", "."); self.git(d, "commit", "-qm", "rel")
            env = {"LYNX_TAG_ROOT": d}
            rc, out = self.sh("tag_release.sh", "1.2.4", env=env)
            self.assertEqual(rc, 1); self.assertIn("!= LynxIndexCLI.VERSION", out)
            rc, out = self.sh("tag_release.sh", "abc", env=env)
            self.assertEqual(rc, 1); self.assertIn("Usage", out)
            rc, out = self.sh("tag_release.sh", "1.2.3", env=env)
            self.assertEqual(rc, 0, out)
            self.assertIn("git push origin v1.2.3", out)
            self.assertEqual(self.git(d, "cat-file", "-t", "v1.2.3"), "tag")
            self.assertEqual(self.git(d, "rev-parse", "v1.2.3^{commit}"), self.git(d, "rev-parse", "HEAD"))
            rc, out = self.sh("tag_release.sh", "1.2.3", env=env)
            self.assertEqual(rc, 1); self.assertIn("already exists", out)

    def test_new_scripts_have_file_purpose_and_stay_small(self):
        for n in ("jtl_checkout.sh", "tag_release.sh"):
            with open(os.path.join(HERE, n)) as f:
                text = f.read()
            self.assertRegex(text, r"@file_purpose")
            self.assertNotRegex(text, r"(?m)^\s*set\s+-\w*[eu]")
            self.assertLess(len(text), 9.5 * 1024)


if __name__ == "__main__":
    unittest.main()
