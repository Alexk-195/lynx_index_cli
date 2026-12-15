#!/usr/bin/env python3
# @file_purpose Ticket 3053 prototype (step D tool): finds command NAMES in texts (def strings, commands/docs, Markdown, Java literals) and proposes {{entity}} placeholders; dry mode counts per file group.
"""
Usage:
  name_refs.py scan  [--verbose] FILE...        classify every occurrence (AUTO / REVIEW / word) and print counts
  name_refs.py apply FILE... --out DIR          write placeholder versions ({{entity}} for AUTO hits) under DIR
  name_refs.py java  [--verbose] FILE...        count Java string literals that name a command (comments stripped)

Run from the project root. Rule (ticket 3057): a one-word name in a comma/and/or list next to an AUTO name is REVIEW.

Classes of an occurrence of a command entity name n (word boundary; '_' is a word character):
  skip   : part of a path/file/flag/key: preceded by one of - . / \\ $ @ or followed by '=', '/', '.<letter>' or '-<letter>';
           SQL count(*); eval mode values (after '--mode ', before ' mode')
  AUTO   : n contains '_' (unambiguous: read_file_lines, find_files, ...), or any name in call form 'n(',
           or in command position in a code line ('./run.sh run n', 'lynx_index n', '> n ')
  REVIEW : a one-word name (search, count, grep, ...) alone in backticks `n` or after use/via/with/call/run/see/then
  word   : any other one-word occurrence (ordinary English, left alone)
In .def files only the text inside "..." is scanned (structural lines command(...)/public_name(...)/alias(...) never).
"""
import os
import re
import sys

ROOT = os.getcwd()


def entity_names():
    names = []
    gdir = os.path.join(ROOT, "commands", "groups")
    for f in sorted(os.listdir(gdir)):
        if f.endswith(".def"):
            for line in open(os.path.join(gdir, f), encoding="utf-8"):
                m = re.match(r"\s*command\((\w+)\)", line)
                if m:
                    names.append(m.group(1))
    return names


NAMES = entity_names()
NAME_RE = re.compile(r"(?<![\w./\\$@-])(" + "|".join(sorted(NAMES, key=len, reverse=True)) + r")(?!\w)")
CUE = re.compile(r"(?:\b(?:use|via|with|call|run|see|then|Use|Via|With|Call|Run|See|Then)\s+)$")
_AUTO_NAMES = "|".join(sorted((n for n in NAMES if "_" in n), key=len, reverse=True))
LIST_BEFORE = re.compile(r"(?<![\w])(?:" + _AUTO_NAMES + r")[`\"')]*\s*(?:,|,? and|,? or|/)\s*[`\"(]*$")
LIST_AFTER = re.compile(r"[`\"')]*\s*(?:,|,? and|,? or|/)\s*[`\"(]*(?:" + _AUTO_NAMES + r")(?!\w)")
CMDPOS = re.compile(r"(?:\./run\.sh run\s+|lynx_index\s+|^\s*>\s*)$")


def classify(text, m):
    n = m.group(1)
    s, e = m.start(1), m.end(1)
    after = text[e:e + 2]
    if after[:1] in ("=", "/") or re.match(r"[.-][A-Za-z]", after):
        return "skip"
    if text[e:e + 3] == "(*)" or re.search(r"--mode\s+$", text[max(0, s - 8):s]) or text[e:e + 5] == " mode":
        return "skip"   # SQL count(*), eval --mode values
    if "_" in n or after[:1] == "(":
        return "AUTO"
    line_start = text.rfind("\n", 0, s) + 1
    before = text[line_start:s]
    if CMDPOS.search(before):
        return "AUTO"
    if (s > 0 and text[s - 1] == "`" and text[e:e + 1] == "`") or CUE.search(before):
        return "REVIEW"
    if LIST_BEFORE.search(text[max(0, s - 60):s]) or LIST_AFTER.match(text, e):
        return "REVIEW"   # one-word name in a comma/and/or list next to an AUTO name: find_element, outline, read_element
    return "word"


def def_strings(text):
    """Spans (start, end) of the quoted strings in a .def file (comment lines skipped)."""
    spans = []
    pos = 0
    for line in text.splitlines(keepends=True):
        if not line.lstrip().startswith("//"):
            for m in re.finditer(r'"((?:[^"\\]|\\.)*)"', line):
                spans.append((pos + m.start(1), pos + m.end(1)))
        pos += len(line)
    return spans


def occurrences(path, text):
    spans = def_strings(text) if path.endswith(".def") else [(0, len(text))]
    for a, b in spans:
        for m in NAME_RE.finditer(text, a, b):
            yield m, classify(text, m)


def group_of(path):
    if path.endswith(".def"):
        return "def strings"
    if "/commands/docs/" in "/" + path:
        return "commands/docs"
    if path.endswith("SKILL.md"):
        return "SKILL.md"
    if path.endswith(".java"):
        return "java"
    return "docs (" + os.path.basename(path) + ")"


def scan(files, verbose):
    totals = {}
    for p in files:
        text = open(p, encoding="utf-8").read()
        g = group_of(p)
        t = totals.setdefault(g, {"AUTO": 0, "REVIEW": 0, "word": 0, "skip": 0, "files": 0})
        t["files"] += 1
        for m, c in occurrences(p, text):
            t[c] += 1
            if verbose and c in ("AUTO", "REVIEW"):
                ln = text.count("\n", 0, m.start()) + 1
                ctx = text[max(0, m.start() - 30):m.end() + 20].replace("\n", " ")
                print(f"{c:6} {p}:{ln}: ...{ctx}...")
    print(f"{'group':28} {'files':>5} {'AUTO':>6} {'REVIEW':>6} {'word':>6} {'skip':>6}")
    for g, t in totals.items():
        print(f"{g:28} {t['files']:5} {t['AUTO']:6} {t['REVIEW']:6} {t['word']:6} {t['skip']:6}")


def apply(files, out, include_review):
    for p in files:
        text = open(p, encoding="utf-8").read()
        parts, last = [], 0
        for m, c in occurrences(p, text):
            if c == "AUTO" or (include_review and c == "REVIEW"):
                parts.append(text[last:m.start(1)])
                parts.append("{{" + m.group(1) + "}}")
                last = m.end(1)
        parts.append(text[last:])
        dst = os.path.join(out, p)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        open(dst, "w", encoding="utf-8").write("".join(parts))


JAVA_LIT = re.compile(r'"(?:[^"\\\n]|\\.)*"')
GENERATED = ("PN.java", "McpToolRegistrar.java", "CommandRegistrar.java", "LynxIndexConfiguration.java")


def strip_comments(src):
    out, i, n = [], 0, len(src)
    while i < n:
        if src.startswith("//", i):
            j = src.find("\n", i)
            i = n if j < 0 else j
        elif src.startswith("/*", i):
            j = src.find("*/", i + 2)
            seg = src[i:(n if j < 0 else j + 2)]
            out.append("\n" * seg.count("\n"))
            i = n if j < 0 else j + 2
        elif src[i] == '"':
            if src.startswith('"""', i):
                j = src.find('"""', i + 3)
                j = n if j < 0 else j + 3
            else:
                m = JAVA_LIT.match(src, i)
                j = m.end() if m else i + 1
            out.append(src[i:j])
            i = j
        elif src[i] == "'":
            m = re.compile(r"'(?:[^'\\\n]|\\.)*'").match(src, i)
            j = m.end() if m else i + 1
            out.append(src[i:j])
            i = j
        else:
            out.append(src[i])
            i += 1
    return "".join(out)


def generated_lines(path, src):
    """Line numbers of the generated parts of a commands/*Command.java (outside the manual sections)."""
    if "/commands/" not in path or "//--jtl--" not in src:
        return set()
    gen, manual = set(), False
    for k, line in enumerate(src.splitlines(), 1):
        if "//--jtl--" in line and "--begin--" in line:
            manual = True
        elif "//--jtl--" in line and "--end--" in line:
            manual = False
        elif not manual:
            gen.add(k)
    return gen


def java(files, verbose):
    lits = auto_lits = review_lits = 0
    per_file = {}
    for p in files:
        if os.path.basename(p) in GENERATED:
            continue
        raw = open(p, encoding="utf-8").read()
        gen = generated_lines(p, raw)
        src = strip_comments(raw)
        for m in JAVA_LIT.finditer(src):
            ln = src.count("\n", 0, m.start()) + 1
            if ln in gen:
                continue
            lit = m.group(0)
            classes = [classify(lit, x) for x in NAME_RE.finditer(lit)]
            if not classes:
                continue
            lits += 1
            if "AUTO" in classes:
                auto_lits += 1
                per_file[p] = per_file.get(p, 0) + 1
                if verbose:
                    print(f"AUTO   {p}:{ln}: {lit[:110]}")
            elif "REVIEW" in classes:
                review_lits += 1
                if verbose:
                    print(f"REVIEW {p}:{ln}: {lit[:110]}")
    print(f"java: literals with any name {lits}, AUTO {auto_lits} in {len(per_file)} files, REVIEW {review_lits}")
    for p, c in sorted(per_file.items(), key=lambda x: -x[1])[:12]:
        print(f"  {c:4} {p}")


if __name__ == "__main__":
    args = sys.argv[1:]
    verbose = "--verbose" in args
    args = [a for a in args if a != "--verbose"]
    mode = args.pop(0)
    if mode == "scan":
        scan(args, verbose)
    elif mode == "apply":
        i = args.index("--out")
        out = args[i + 1]
        rev = "--review" in args
        files = [a for a in args[:i] if a != "--review"]
        apply(files, out, rev)
    elif mode == "java":
        java(args, verbose)
