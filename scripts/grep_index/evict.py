#!/usr/bin/env python3
# @file_purpose Evicts files from the OS page cache (posix_fadvise DONTNEED, no root) to measure cold-cache grep latency (ticket 3020).
# @keywords evict page cache fadvise DONTNEED cold cache grep benchmark file list ticket 3020
"""Usage: evict.py ARG... ; an ARG ending in .txt is a list file with one path per line, any other ARG is a file or a
directory (walked recursively) to evict itself."""
import os, sys
n = 0
for lf in sys.argv[1:]:
    paths = [l.rstrip('\n') for l in open(lf, encoding='utf-8', errors='surrogateescape')] if lf.endswith('.txt') else [lf]
    for p in paths:
        todo = [p]
        if os.path.isdir(p):
            todo = [os.path.join(d, f) for d, _, fs in os.walk(p) for f in fs]
        for q in todo:
            try:
                fd = os.open(q, os.O_RDONLY)
            except OSError:
                continue
            os.posix_fadvise(fd, 0, 0, os.POSIX_FADV_DONTNEED)
            os.close(fd)
            n += 1
print(f"evicted {n} files", file=sys.stderr)
