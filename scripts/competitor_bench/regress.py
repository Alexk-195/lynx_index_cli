# @file_purpose Ranking regression check for releases (ticket 2970): lynx-only run of the trimmed benchmark sets on a scratch Meilisearch, compared with a stored baseline, verdict OK or LOOK
# @keywords ranking regression check release baseline lynx search hit@1 MRR verdict OK LOOK advisory scratch meilisearch timeout doxygen scifact linux cgal exit code
"""Usage: regress.py [--home DIR] [--baseline FILE] [--write_baseline] [--sets a,b] [--meili_port N] [--mcp_port N]

Runs plain MCP `search` (no scoring, no API calls) of lynx only on the sets in SETS and compares hit@1, hit@5 and MRR with
`regress_baseline.json` (next to this script). Verdict LOOK when hit@1 dropped by more than 4 points or MRR by more than 0.03 on
any set, else OK. Advisory: LOOK asks for a recorded decision, not an automatic stop. Exit code 0 = OK, 1 = LOOK, 2 = could not run.
Sets whose prepared data is missing are skipped and listed (not a LOOK). The baseline is a guard, never a target to tune to.

Scratch services only: Meilisearch (default port 7790) and one lynx MCP server per index group (default 7791, 7792) under `timeout`,
data below --home (default ~/.cache/lynx_regress). Never 7700, 7701, 7815 or 8765, never the live index or database.
--home/regress_env.json may override: {"work": dir, "meili_data": dir, "groups": {"k": {"db": file, "index": name}, "s": {...}}}."""
import argparse
import json
import os
import signal
import socket
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, HERE)

BASELINE = os.path.join(HERE, "regress_baseline.json")
FORBIDDEN_PORTS = (7700, 7701, 7815, 8765)
MARGIN_HIT1 = 0.04   # more than 4 points of hit@1
MARGIN_MRR = 0.03    # more than 0.03 of MRR
# name -> (corpus, query form, index group, max_file_kb). Group "k" = kernel and CGAL index, "s" = the rest.
SETS = {
    "doxygen": ("doxygen", "keywords", "s", 512),
    "scifact": ("scifact", "question", "s", 0),
    "linux": ("linux", "keywords", "k", 512),
    "cgal": ("cgal", "keywords", "k", 512),
}
AUTO_PREPARE = ("doxygen", "scifact")  # prepared on demand; linux and cgal only where the data already exists


# ---------- pure logic (unit tested, no services) ----------

def compare_set(cur, base):
    """cur, base: {"hit@1", "hit@5", "mrr"} -> dict with the three deltas (cur - base, rounded) and look (bool)."""
    d = {k: round(cur[k] - base[k], 4) for k in ("hit@1", "hit@5", "mrr")}
    look = (-d["hit@1"] > MARGIN_HIT1 + 1e-9) or (-d["mrr"] > MARGIN_MRR + 1e-9)
    return {"delta": d, "look": look}


def verdict(results, baseline_sets, skipped=()):
    """results: {set: metrics}. Returns (verdict 'OK'|'LOOK', exit code, per-set list). A set without a baseline entry is reported
    as 'no baseline' and does not count. Skipped sets are not compared."""
    rows, look = [], False
    for name, cur in results.items():
        base = baseline_sets.get(name)
        if base is None:
            rows.append({"set": name, "cur": cur, "base": None, "delta": None, "look": False})
            continue
        c = compare_set(cur, base)
        look = look or c["look"]
        rows.append({"set": name, "cur": cur, "base": base, "delta": c["delta"], "look": c["look"]})
    v = "LOOK" if look else "OK"
    return v, (1 if look else 0), rows


def format_report(v, rows, skipped):
    out = ["%-10s %-24s %-24s %s" % ("set", "hit@1 / hit@5 / MRR", "delta to baseline", "")]
    for r in rows:
        c = r["cur"]
        cur = "%.3f / %.3f / %.3f" % (c["hit@1"], c["hit@5"], c["mrr"])
        if r["delta"] is None:
            out.append("%-10s %-24s %-24s" % (r["set"], cur, "no baseline"))
        else:
            d = r["delta"]
            out.append("%-10s %-24s %+.3f / %+.3f / %+.3f   %s" % (r["set"], cur, d["hit@1"], d["hit@5"], d["mrr"], "LOOK" if r["look"] else "ok"))
    for name, why in skipped:
        out.append("%-10s skipped: %s" % (name, why))
    out.append("margins: hit@1 drop > %.2f or MRR drop > %.2f on any set means LOOK (advisory)" % (MARGIN_HIT1, MARGIN_MRR))
    out.append("VERDICT: " + v)
    return "\n".join(out)


def metrics_of(summary):
    return {"n": summary["n"], "hit@1": summary["hit@1"], "hit@5": summary["hit@5"], "mrr": summary["mrr"]}


# ---------- scratch services ----------

def port_free(p):
    with socket.socket() as s:
        s.settimeout(0.5)
        return s.connect_ex(("127.0.0.1", p)) != 0


def check_ports(ports):
    for p in ports:
        if p in FORBIDDEN_PORTS:
            raise SystemExit("port %d belongs to a live service, refusing" % p)
        if not port_free(p):
            raise SystemExit("port %d is already in use; choose another (--meili_port, --mcp_port) instead of reusing a service" % p)


def load_env(home):
    env = {"work": os.path.join(home, "work"), "meili_data": os.path.join(home, "meili", "data.ms"),
           "groups": {"k": {"db": os.path.join(home, "lynx_k", "lynx.db"), "index": "regress_k"},
                      "s": {"db": os.path.join(home, "lynx_s", "lynx.db"), "index": "regress_s"}}}
    p = os.path.join(home, "regress_env.json")
    if os.path.exists(p):
        o = json.load(open(p))
        env["work"], env["meili_data"] = o.get("work", env["work"]), o.get("meili_data", env["meili_data"])
        for g, v in o.get("groups", {}).items():
            env["groups"][g].update(v)
    return env


def write_cfg(home, g, grp, meili_port, mcp_port):
    d = os.path.join(home, "lynx_" + g)
    os.makedirs(d, exist_ok=True)
    base = {}
    live = os.path.join(ROOT, "configuration.json")
    if os.path.exists(live):
        base = json.load(open(live))
    base.update({"database_name": grp["db"], "meili_host": "http://localhost:%d" % meili_port, "meili_index_name": grp["index"],
                 "mcp_http_enabled": "True", "mcp_http_bind_address": "127.0.0.1", "mcp_http_port": str(mcp_port),
                 "mcp_http_auth_token": "None", "auto_refresh_enabled": "False",
                 "history_file": os.path.join(d, "hist"), "log_file": os.path.join(d, "lynx.log")})
    os.makedirs(os.path.dirname(grp["db"]), exist_ok=True)
    cfg = os.path.join(d, "cfg.json")
    json.dump(base, open(cfg, "w"), indent=1)
    return cfg


def spawn(cmd, logfile, cwd=None, env=None):
    return subprocess.Popen(cmd, stdout=open(logfile, "w"), stderr=subprocess.STDOUT, cwd=cwd, env=env, start_new_session=True)


def wait_for(fn, seconds, what):
    t = time.time()
    while time.time() - t < seconds:
        if fn():
            return
        time.sleep(1)
    raise SystemExit("timeout waiting for " + what)


def have_data(work, corpus):
    return os.path.isdir(os.path.join(work, "corpora", corpus)) and os.path.exists(os.path.join(work, "queries", corpus + ".jsonl"))


def run_sets(a, names, skipped):
    import adapters as A
    import bench
    import common
    env = load_env(a.home)
    work = env["work"]
    todo = []
    for n in names:
        corpus = SETS[n][0]
        if not have_data(work, corpus) and n in AUTO_PREPARE:
            r = subprocess.run([sys.executable, os.path.join(HERE, "prepare.py"), work, corpus], capture_output=True, text=True)
            if r.returncode != 0:
                skipped.append((n, "prepare failed: " + (r.stderr or r.stdout)[-200:].strip()))
                continue
        if not have_data(work, corpus):
            skipped.append((n, "prepared data missing under %s" % work))
            continue
        todo.append(n)
    if not todo:
        return {}
    groups = sorted({SETS[n][2] for n in todo})
    ports = [a.meili_port] + [a.mcp_port + i for i in range(len(groups))]
    check_ports(ports)
    key = os.environ.setdefault("MEILI_MASTER_KEY", "aSampleMasterKey123456")
    os.makedirs(a.home, exist_ok=True)
    os.makedirs(env["meili_data"], exist_ok=True)
    procs = []
    results = {}
    try:
        meili_url = "http://127.0.0.1:%d" % a.meili_port
        procs.append(spawn(["timeout", str(a.timeout), a.meili_bin, "--master-key", key, "--db-path", env["meili_data"],
                            "--http-addr", "127.0.0.1:%d" % a.meili_port, "--log-level", "WARN"], os.path.join(a.home, "meili.log")))
        wait_for(lambda: _healthy(meili_url), 120, "scratch Meilisearch")
        urls = {}
        for i, g in enumerate(groups):
            port = a.mcp_port + i
            cfg = write_cfg(a.home, g, env["groups"][g], a.meili_port, port)
            out = os.path.join(a.home, "lynx_%s" % g, "server.out")
            procs.append(spawn(["timeout", str(a.timeout), "./run.sh", "run", "--config", cfg, "--headless"], out, cwd=ROOT))
            wait_for(lambda o=out: "Listening on" in open(o).read(), 900, "lynx MCP server " + g)
            urls[g] = (cfg, "http://127.0.0.1:%d/mcp" % port)
        for n in todo:
            corpus, form, g, kb = SETS[n]
            cfg, url = urls[g]
            queries = common.read_jsonl(os.path.join(work, "queries", corpus + ".jsonl"))
            ad = A.LynxAdapter(url, ROOT, cfg, kb, meili_url)
            ad.build(os.path.join(work, "corpora", corpus), corpus, os.path.join(work, "idx"))
            rows = bench.run_queries(ad, queries, form)
            errs = sum(1 for r in rows if r["error"])
            if errs:
                print("warning: %s: %d query errors (counted as misses)" % (n, errs), flush=True)
            results[n] = metrics_of(common.summarize(rows))
            print("[%s] %s" % (n, results[n]), flush=True)
    finally:
        for p in procs:
            try:
                os.killpg(p.pid, signal.SIGTERM)
            except Exception:
                pass
    return results


def _healthy(url):
    import urllib.request
    try:
        return urllib.request.urlopen(url + "/health", timeout=3).status == 200
    except Exception:
        return False


def lynx_version():
    import re
    t = open(os.path.join(ROOT, "src", "lynxindex", "LynxIndexCLI.java")).read()
    m = re.search(r'VERSION = "([^"]+)"', t)
    return m.group(1) if m else "unknown"


def main():
    ap = argparse.ArgumentParser(description="Ranking regression check (lynx only, advisory). Exit 0 OK, 1 LOOK, 2 could not run.")
    ap.add_argument("--home", default=os.path.expanduser("~/.cache/lynx_regress"))
    ap.add_argument("--baseline", default=BASELINE)
    ap.add_argument("--sets", default=",".join(SETS))
    ap.add_argument("--meili_port", type=int, default=7790)
    ap.add_argument("--mcp_port", type=int, default=7791, help="first MCP port; one more per index group")
    ap.add_argument("--meili_bin", default=os.environ.get("MEILI_BIN", "meilisearch"))
    ap.add_argument("--timeout", type=int, default=7200, help="seconds after which the scratch services expire by themselves")
    ap.add_argument("--write_baseline", action="store_true", help="store this run as the new baseline (deliberate; note why in the ticket result)")
    ap.add_argument("--note", default="", help="free text stored with --write_baseline (corpus revisions, machine, reason)")
    a = ap.parse_args()
    names = [n for n in a.sets.split(",") if n]
    for n in names:
        if n not in SETS:
            raise SystemExit("unknown set " + n)
    skipped = []
    results = run_sets(a, names, skipped)
    if not results:
        print("no set could be run\n" + "\n".join("%s skipped: %s" % s for s in skipped))
        sys.exit(2)
    if a.write_baseline:
        base = json.load(open(a.baseline)) if os.path.exists(a.baseline) else {"sets": {}}
        base.update({"date": time.strftime("%Y-%m-%d"), "lynx_version": lynx_version(), "margins": {"hit@1": MARGIN_HIT1, "mrr": MARGIN_MRR},
                     "note": a.note or base.get("note", "")})
        base.setdefault("sets", {}).update(results)
        for n in results:
            base["sets"][n]["form"] = SETS[n][1]
        json.dump(base, open(a.baseline, "w"), indent=1)
        print("baseline written to " + a.baseline)
    baseline = json.load(open(a.baseline))["sets"]
    v, code, rows = verdict(results, baseline, skipped)
    print(format_report(v, rows, skipped))
    sys.exit(code)


if __name__ == "__main__":
    main()
