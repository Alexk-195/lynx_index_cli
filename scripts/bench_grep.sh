#!/bin/bash
# @file_purpose Benchmark harness for the CLI grep command (regex, --fixed, --ignore_case, multi-line needle, --count) on the read-only kernel corpus DB.
# @keywords bench_grep grep benchmark wall time peak RSS best of N kernel_index.db scenarios multi-line needle count profile warm cache tickets 1870 1880 1890
# Usage: [REPS=3] [BASE=1] [PROF="--profile false"] scripts/bench_grep.sh ; prints "scenario<TAB>best_wall_s<TAB>maxrss_mb<TAB>summaryline"
#   BASE=1  only the scenarios every grep version supports (no multi-line needle / --count), for before/after comparison with old builds
#   PROF    extra args appended to every run; default "--profile false" (use PROF="" with builds that predate --profile)
#   DUMP=dir  also stores the cleaned output of every run
# Uses the already-built classes in build/ (run ./run.sh build first). Never writes to the DB. Warm page cache (run once to warm).
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CFG="${CFG:-$ROOT/configuration.kernel.json}"
CP="${BUILD:-$ROOT/build}:$ROOT/external/sqlite-jdbc/sqlite-jdbc-3.51.1.0.jar:$(ls $ROOT/external/jackson/jackson-*.jar | tr '\n' ':')"
REPS="${REPS:-3}"
PROF="${PROF---profile false}"
export LC_NUMERIC=C
TMP="${TMPDIR:-/tmp}/bench_grep_$$"
run() { # scenario, grep args...
  local name="$1"; shift
  local best=999999 rss=0 line=""
  for i in $(seq 1 $REPS); do
    local t0=$(date +%s.%N)
    /usr/bin/time -f "%M" -o $TMP.rss timeout 600 java -Xmx2g -cp "$CP" lynxindex.LynxIndexCLI --config "$CFG" grep "$@" $PROF > $TMP.out 2>&1
    local t1=$(date +%s.%N)
    local w=$(echo "$t1 - $t0" | bc)
    if (( $(echo "$w < $best" | bc) )); then best=$w; fi
    rss=$(( $(tail -1 $TMP.rss) / 1024 ))
    line="$(sed 's/\x1b\[[0-9;]*m//g' $TMP.out | grep -v 'so far' | grep -E 'match\(es\)|matching line|No matches' | head -1)"
  done
  printf "%s\t%.2f\t%d\t%s\n" "$name" "$best" "$rss" "$line"
  [ -n "$DUMP" ] && sed 's/\x1b\[[0-9;]*m//g' $TMP.out > "$DUMP/$name.txt"
  rm -f $TMP.out $TMP.rss
}
run rare_fixed_linux     kmalloc_node --fixed --source linux
run common_fixed_linux   static --fixed --source linux --limit 200
run nomatch_fixed_linux  zzqx_nosuch_ --fixed --source linux
run rare_fixed_all       kmalloc_node --fixed
run common_fixed_all     static --fixed --limit 200
run nomatch_fixed_all    zzqx_nosuch_ --fixed
run anchored_linux       '^#include <linux/slab\.h>$' --source linux
run nomatch_regex_linux  'zzqx_nosuch_\d+' --source linux
run nomatch_regex_all    'zzqx_nosuch_\d+'
run icase_linux          KMALLOC_NODE --ignore_case --source linux
if [ -z "$BASE" ]; then
  run multiline_linux    $'static int __init\n' --fixed --source linux
  run multiline_all      $'static int __init\n' --fixed
  run count_linux        kmalloc_node --fixed --count true --source linux
  run count_all          kmalloc_node --fixed --count true
fi
# worst case for the regex path: no extractable literal (class + alternation), needs decode + per-line regex
[ -n "$EXTRA" ] && run nolit_linux '[z]zqx_(nosuch|other)\d+' --source linux
