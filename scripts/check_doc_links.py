#!/usr/bin/env python3
# @file_purpose Checks relative markdown links and #anchors in all repo .md files (GitHub-style heading anchors), skipping external, build, dist, tickets/done, tickets/archive, docs/history
# @keywords link checker markdown anchors relative links documentation broken links github slug headings
"""Check relative markdown links and anchors.

Usage: scripts/check_doc_links.py [--ignored] [FILE_OR_DIR...]

Checks every `[text](target)` and `![alt](target)` link of the .md files (default: whole repo).
http(s)/mailto links are ignored, code blocks and inline code are skipped. A link target is
resolved relative to the file; `#anchor` must match a GitHub-style heading slug of the target
file (or of the file itself). Files below the excluded folders are not checked; with --ignored
the number of broken links in the excluded historical folders is printed as information.
Exit code 1 when a broken link is found in a checked file.
"""
import os, re, sys
from urllib.parse import unquote

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
EXCLUDED = ["external", "build", "dist", "tickets/done", "tickets/archive", "docs/history", "scripts/public_overlay", ".git"]
FENCE = re.compile(r"^\s*(```|~~~)")
INLINE_CODE = re.compile(r"`+[^`\n]*`+")
LINK = re.compile(r"!?\[(?:[^\]\\]|\\.)*\]\(\s*(<[^>]*>|[^)\s]*)(?:\s+(?:\"[^\"]*\"|'[^']*'))?\s*\)")
HEADING = re.compile(r"^ {0,3}(#{1,6})\s+(.*?)\s*#*\s*$")


def is_excluded(rel):
    rel = rel.replace(os.sep, "/")
    return any(rel == e or rel.startswith(e + "/") for e in EXCLUDED)


def slug(text):
    """GitHub heading anchor: strip inline markup, lowercase, drop punctuation, spaces to '-'."""
    text = re.sub(r"!?\[([^\]]*)\]\([^)]*\)", r"\1", text)
    text = text.replace("`", "")
    text = re.sub(r"<[^>]+>", "", text)
    text = text.strip().lower()
    out = []
    for ch in text:
        if ch.isalnum() or ch in "-_":
            out.append(ch)
        elif ch == " ":
            out.append("-")
    return "".join(out)


def strip_code(lines):
    """Yield (lineno, text) of the non-code lines with inline code removed."""
    fence = None
    for n, line in enumerate(lines, 1):
        m = FENCE.match(line)
        if m:
            if fence is None:
                fence = m.group(1)
            elif m.group(1) == fence:
                fence = None
            continue
        if fence is None:
            yield n, line


def anchors_of(path, cache={}):
    if path in cache:
        return cache[path]
    seen, result = {}, set()
    try:
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
    except OSError:
        cache[path] = result
        return result
    for _, line in strip_code(lines):
        m = HEADING.match(line)
        if m:
            s = slug(m.group(2))
            k = seen.get(s, 0)
            result.add(s if k == 0 else "%s-%d" % (s, k))
            seen[s] = k + 1
        for h in re.findall(r'<a\s+(?:name|id)="([^"]+)"', line):
            result.add(h)
    cache[path] = result
    return result


def check_file(path):
    """Return a list of (lineno, target, problem) for one markdown file."""
    problems = []
    with open(path, encoding="utf-8", errors="replace") as f:
        lines = f.read().splitlines()
    for n, line in strip_code(lines):
        line = INLINE_CODE.sub("", line)
        for m in LINK.finditer(line):
            target = m.group(1).strip()
            if target.startswith("<") and target.endswith(">"):
                target = target[1:-1]
            if not target or re.match(r"^[a-zA-Z][a-zA-Z0-9+.-]*:", target):
                continue
            file_part, _, frag = target.partition("#")
            file_part = unquote(file_part)
            dest = path if not file_part else os.path.normpath(os.path.join(os.path.dirname(path), file_part))
            if file_part and not os.path.exists(dest):
                problems.append((n, target, "file not found"))
            elif frag and os.path.isfile(dest) and dest.endswith(".md"):
                if unquote(frag).lower() not in anchors_of(dest):
                    problems.append((n, target, "anchor not found"))
    return problems


def collect(args, include_excluded=False):
    roots = [os.path.abspath(a) for a in args] or [ROOT]
    for r in roots:
        if os.path.isfile(r):
            yield r
            continue
        for d, dirs, files in os.walk(r):
            rel = os.path.relpath(d, ROOT)
            dirs[:] = sorted(x for x in dirs if x != ".git" and (include_excluded or not is_excluded(os.path.join(rel, x))))
            for fn in sorted(files):
                if fn.endswith(".md"):
                    yield os.path.join(d, fn)


def main(argv):
    ignored = "--ignored" in argv
    args = [a for a in argv if a != "--ignored"]
    bad = 0
    for p in collect(args):
        for n, target, why in check_file(p):
            print("%s:%d: %s: %s" % (os.path.relpath(p, ROOT), n, why, target))
            bad += 1
    if ignored:
        info = {}
        for p in collect(args, True):
            rel = os.path.relpath(p, ROOT)
            if is_excluded(rel):
                top = next(e for e in EXCLUDED if rel.replace(os.sep, "/").startswith(e + "/"))
                info[top] = info.get(top, 0) + len(check_file(p))
        for k, v in sorted(info.items()):
            print("ignored (historical) %s: %d broken links" % (k, v))
    print("%d broken link(s)" % bad)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
