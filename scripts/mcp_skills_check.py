#!/usr/bin/env python3
# @file_purpose End-to-end check of the MCP Skills extension against a running lynx_index HTTP MCP server (speaks 2026-07-28 like a host)
# @keywords server/discover skills/list skills/get resources/read skill:// digest sha256 size frontmatter MCP-Protocol-Version Mcp-Method Mcp-Name io.modelcontextprotocol/skills
"""Loads every skill a server publishes the way an MCP host does and verifies it.

Steps: server/discover (extension declared?), skills/list, then per skill: resources/read of SKILL.md with size,
digest and front-matter check, relative references `references/...` resolved against the skill root, every manifest
file read and verified, skills/get equal to the listing entry, and an unknown URI rejected with -32602.
Also checks that a legacy initialize without the extension still gets 2024-11-05 and capabilities {tools}.

Usage: scripts/mcp_skills_check.py [URL] [--token TOKEN]     (default URL http://127.0.0.1:8765/mcp)
Exit code 0 when all checks pass. Standard library only; read-only requests.
"""
import argparse
import hashlib
import json
import re
import sys
import urllib.error
import urllib.request

VERSION = "2026-07-28"
META = {
    "io.modelcontextprotocol/protocolVersion": VERSION,
    "io.modelcontextprotocol/clientInfo": {"name": "mcp_skills_check", "version": "1.0.0"},
    "io.modelcontextprotocol/clientCapabilities": {"extensions": {"io.modelcontextprotocol/skills": {}}},
}


class Client:
    def __init__(self, url, token):
        self.url, self.token, self.next_id = url, token, 1

    def post(self, body, headers):
        h = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        h.update(headers)
        if self.token:
            h["Authorization"] = "Bearer " + self.token
        req = urllib.request.Request(self.url, data=json.dumps(body).encode("utf-8"), headers=h, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=30) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except urllib.error.HTTPError as e:
            raw = e.read().decode("utf-8")
            return e.code, (json.loads(raw) if raw else None)

    def call(self, method, params=None, name=None):
        """A modern request with _meta and the mirrored headers; returns the parsed JSON-RPC response."""
        p = dict(params or {})
        p["_meta"] = META
        body = {"jsonrpc": "2.0", "id": self.next_id, "method": method, "params": p}
        self.next_id += 1
        headers = {"MCP-Protocol-Version": VERSION, "Mcp-Method": method}
        if name is not None:
            headers["Mcp-Name"] = name
        return self.post(body, headers)[1]


def frontmatter(text):
    """Flat `key: value` front matter, typed like McpSkills.parseFrontmatter (enough for a verification)."""
    m = re.match(r"---\r?\n(.*?)\r?\n---\r?\n", text, re.S)
    if not m:
        raise ValueError("no front matter")
    out = {}
    for line in m.group(1).splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        key, _, raw = line.partition(":")
        raw = raw.strip()
        if raw[:1] == "'" and raw[-1:] == "'":
            val = raw[1:-1].replace("''", "'")
        elif raw[:1] == '"' and raw[-1:] == '"':
            val = json.loads(raw)
        elif raw in ("true", "false"):
            val = raw == "true"
        elif re.fullmatch(r"-?(0|[1-9][0-9]*)", raw):
            val = int(raw)
        else:
            val = raw
        out[key.strip()] = val
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("url", nargs="?", default="http://127.0.0.1:8765/mcp")
    ap.add_argument("--token", default=None, help="Bearer token if the server requires one")
    args = ap.parse_args()
    c = Client(args.url, args.token)
    failures = []

    def check(cond, what):
        print(("OK   " if cond else "FAIL ") + what)
        if not cond:
            failures.append(what)

    status, legacy = c.post({"jsonrpc": "2.0", "id": 0, "method": "initialize",
                             "params": {"protocolVersion": "2025-06-18", "capabilities": {}}}, {})
    res = (legacy or {}).get("result", {})
    check(status == 200 and res.get("protocolVersion") == "2024-11-05" and res.get("capabilities") == {"tools": {}},
          "legacy initialize without the extension unchanged (2024-11-05, {tools})")

    disc = c.call("server/discover").get("result", {})
    caps = disc.get("capabilities", {})
    check("io.modelcontextprotocol/skills" in caps.get("extensions", {}) and "resources" in caps,
          "server/discover declares resources and io.modelcontextprotocol/skills")
    server_version = disc.get("_meta", {}).get("io.modelcontextprotocol/serverInfo", {}).get("version")
    print("     server version:", server_version)

    listing = c.call("skills/list").get("result", {})
    check(listing.get("resultType") == "complete" and "ttlMs" in listing and "cacheScope" in listing,
          "skills/list is a complete, cacheable result")
    for entry in listing.get("skills", []):
        uri = entry["uri"]
        manifest = {r["uri"]: r for r in entry["resources"]}
        check(uri in manifest, f"{uri}: SKILL.md is in its manifest")
        check(uri.rsplit("/", 2)[-2] == entry["frontmatter"].get("name"), f"{uri}: last path segment equals name")
        texts = {}
        for furi, meta in manifest.items():
            r = c.call("resources/read", {"uri": furi}, name=furi).get("result", {})
            data = r.get("contents", [{}])[0].get("text", "").encode("utf-8")
            texts[furi] = data.decode("utf-8")
            check(len(data) == meta["size"] and "sha256:" + hashlib.sha256(data).hexdigest() == meta["digest"],
                  f"{furi}: size {meta['size']} and digest verified")
        check(frontmatter(texts[uri]) == entry["frontmatter"], f"{uri}: front matter equals the entry")
        root = uri[: -len("SKILL.md")]
        for ref in sorted(set(re.findall(r"`(references/[^`\s]+)`", texts[uri]))):
            check(root + ref in manifest, f"{uri}: relative reference {ref} is in the manifest")
        if server_version and "version" in entry["frontmatter"]:
            check(str(entry["frontmatter"]["version"]) == server_version, f"{uri}: front-matter version equals server version")
        got = c.call("skills/get", {"uri": uri}).get("result", {})
        check(got.get("skill") == entry, f"{uri}: skills/get equals the listing entry")
    check(len(listing.get("skills", [])) > 0, "at least one skill listed")
    bad = "skill://lynx-search/../SKILL.md"
    err = c.call("resources/read", {"uri": bad}, name=bad).get("error", {})
    check(err.get("code") == -32602, "traversal URI rejected with -32602")

    print("\n%d failure(s)" % len(failures))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
