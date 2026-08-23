#!/usr/bin/env bash
# P0.3 — summarize ClackMetric logcat spans into a p50/p95/p99 table.
#
# Usage:
#   adb logcat -s ClackMetric | ./scripts/parse_metrics.sh
#   adb logcat -s ClackMetric -d > /tmp/clack_metrics.log && ./scripts/parse_metrics.sh /tmp/clack_metrics.log
#
# Each ClackMetric logcat line looks like:
#   08-06 18:40:00.123  1234  1234 D ClackMetric: touch2char|37.20
# This groups by span name (touch2char, cold_start, frame, glide_decode, …)
# and prints count / p50 / p95 / p99 in milliseconds.
set -euo pipefail

input="${1:-/dev/stdin}"

awk -F'ClackMetric *: *' '
  NF < 2 { next }
  {
    line = $2
    n = split(line, parts, "|")
    if (n < 2) next
    name = parts[1]
    gsub(/^[ \t]+|[ \t]+$/, "", name)
    val = parts[2] + 0
    if (!(name in seen)) { seen[name] = 1; names[++nn] = name }
    c = ++count[name]
    values[name, c] = val
  }
  END {
    if (nn == 0) { print "No ClackMetric lines found."; exit 0 }
    # insertion-sort span names for stable, readable output (nn is small)
    for (i = 2; i <= nn; i++) {
      key = names[i]; k = i - 1
      while (k >= 1 && names[k] > key) { names[k+1] = names[k]; k-- }
      names[k+1] = key
    }
    printf "%-16s %8s %10s %10s %10s\n", "span", "n", "p50(ms)", "p95(ms)", "p99(ms)"
    for (i = 1; i <= nn; i++) {
      nm = names[i]
      c = count[nm]
      for (j = 1; j <= c; j++) arr[j] = values[nm, j]
      for (j = 2; j <= c; j++) {
        key = arr[j]; k = j - 1
        while (k >= 1 && arr[k] > key) { arr[k+1] = arr[k]; k-- }
        arr[k+1] = key
      }
      p50 = arr[int((c - 1) * 0.50) + 1]
      p95 = arr[int((c - 1) * 0.95) + 1]
      p99 = arr[int((c - 1) * 0.99) + 1]
      printf "%-16s %8d %10.2f %10.2f %10.2f\n", nm, c, p50, p95, p99
      delete arr
    }
  }
' "$input"
