#!/usr/bin/env bash
# Puts the useful lines of a failed build on the run page (GitHub shows at most 10 notes per step).
{ grep -A14 "What went wrong" "$1"; grep -E "^e: |error:|FAILED|AssertionError|ComparisonFailure|requires|compileSdk|Could not|minCompileSdk|incompatible|Exception|^  +[0-9]+\. |at com.nodedev" "$1" | grep -v Deprecated; } | awk '!s[$0]++' | cut -c1-420 | head -80 | split -l 10 - /tmp/err.
for f in /tmp/err.*; do
  [ -s "$f" ] && echo "::error::$(sed 's/%/%25/g' "$f" | awk '{printf "%s%%0A", $0}')"
done
