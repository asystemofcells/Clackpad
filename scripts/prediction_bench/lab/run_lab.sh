#!/bin/bash
# Fast tuning loop for Autocorrect: compiles Autocorrect.kt + ContractionPolicy.kt + one driver with the Kotlin compiler
# that Gradle has already cached (no Android build, about 20 s) and runs it on a JVM.
#
#   BENCH_CACHE=/path/to/cache scripts/prediction_bench/lab/run_lab.sh grid  [-Dgrid="thetaBalanced=0.8,0.9" -Dmatch=0.10 ...]
#       word-level typos + false positives on the TRAIN-derived sets ($BENCH_CACHE/derived/tune, make_tuning_sets.py);
#       -Dgrid overrides AcParams fields (cross product), -Dmatch=P re-fits kOov so the false-positive rate is P percent,
#       -Dverbose=1 lists offenders, -Dcalib=1 prints the posterior calibration table.
#   run_lab.sh grid-dev     the same on the DEV split ($BENCH_CACHE/derived/sets/dev); for looking, not for fitting
#   run_lab.sh noapos [-Dsplit=dev|test]   restore rate of the apostrophe-stripped running text (make_noapos_text.py)
#   run_lab.sh probe -Dwords="hwllo,sorty" [-Dprev=so] [-Dgrid=...]   the candidates, posterior and decision for a few typed words
#   (grid also takes -Dmisses=sub_adj -Dmisscap=N to list the non-word typos of one class the corrector left alone, with their candidates,
#    and -Dverbose=1 -Dwrongreal=1 to list the real-word typos it changed)
#
# The numbers in docs/PREDICTION_BENCHMARK.md "Round 19" that say TRAIN-derived come from `grid`. The Gradle benchmark
# (PredictionBenchmarkTest) is the reporting instrument; this is only the tuning instrument.
set -e
: "${BENCH_CACHE:?set BENCH_CACHE}"
G=${GRADLE_CACHE:-$HOME/.gradle/caches/modules-2/files-2.1}
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=$ROOT/clackpad/app/src/main/kotlin/xyz/mdhv/clackpad
ASSETS=$ROOT/clackpad/app/src/main/assets
OUT=${LAB_OUT:-${TMPDIR:-/tmp}/ac_lab_out}
STD=$(find "$G" -name kotlin-stdlib-2.1.0.jar | head -1)
CP=$(find "$G" -name kotlin-compiler-embeddable-2.1.0.jar | head -1):$STD:$(find "$G" -name kotlin-script-runtime-2.1.0.jar | head -1):$(find "$G" -name kotlin-reflect-1.6.10.jar | head -1):$(find "$G" -name trove4j-1.0.20200330.jar | head -1):$(find "$G" -name kotlin-daemon-embeddable-2.1.0.jar | head -1):$(find "$G" -name annotations-13.0.jar | head -1):$(find "$G" -name kotlinx-coroutines-core-jvm-1.6.4.jar | head -1)

mode=$1; shift
case $mode in
  grid|grid-dev) driver=AcGrid ;;
  noapos) driver=AcNoApos ;;
  probe) driver=AcProbe ;;
  *) echo "usage: run_lab.sh grid|grid-dev|noapos|probe [-Dprops...]"; exit 2 ;;
esac
rm -rf "$OUT"; mkdir -p "$OUT"
java -Xmx1g -cp "$CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn -jvm-target 17 -cp "$STD" -d "$OUT" \
  "$SRC/Autocorrect.kt" "$SRC/ContractionPolicy.kt" "$HERE/$driver.kt" 2>&1 | grep -v "^Picked up" || true
case $mode in
  grid) java -Xmx2g -Dsplit=train -Dfp.cap=1500 "$@" -cp "$OUT:$STD" ${driver}Kt "$ASSETS" "$BENCH_CACHE/derived/tune" ;;
  grid-dev) java -Xmx2g -Dsplit=dev -Dfp.cap=300 "$@" -cp "$OUT:$STD" ${driver}Kt "$ASSETS" "$BENCH_CACHE/derived/sets" ;;
  noapos) java -Xmx2g "$@" -cp "$OUT:$STD" ${driver}Kt "$ASSETS" "$BENCH_CACHE/derived/sets" ;;
  probe) java -Xmx2g "$@" -cp "$OUT:$STD" ${driver}Kt "$ASSETS" ;;
esac 2>&1 | grep -v "^Picked up"
