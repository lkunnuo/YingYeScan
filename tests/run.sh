#!/usr/bin/env bash
# Generate only synthetic input and run the same Android/OpenCV code used by the app.
set -euo pipefail
cd "$(dirname "$0")/.."
src="$PWD"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
serial="${ANDROID_SERIAL:-}"
if [[ -z "$sdk" || ! "$serial" =~ ^emulator-[0-9]+$ ]]; then
  echo "Set ANDROID_HOME and ANDROID_SERIAL to a running Android emulator." >&2
  exit 2
fi
if ! command -v adb >/dev/null; then export PATH="$sdk/platform-tools:$PATH"; fi
device() { adb -s "$serial" "$@"; }
if [[ "$(device get-state)" != device ]]; then exit 2; fi
python="${PYTHON:-python3}"
gradle="${GRADLE:-./gradlew}"
"$gradle" :app:prepareLab
deps="$src/app/build/lab-dependencies"
android="$sdk/platforms/android-35/android.jar"
d8="$sdk/build-tools/35.0.0/d8"
abi="$(device shell getprop ro.product.cpu.abi | tr -d '\r\n')"
test -e "$deps/jni/$abi/libopencv_java4.so"
mkdir -p "$src/app/build"
work="$(mktemp -d "$src/app/build/lab.XXXXXX")"
remote="/data/local/tmp/yingye-${work##*/}"
device shell "mkdir '$remote'"
cleanup() { device shell "rm -rf '$remote'" >/dev/null || true; }
trap cleanup EXIT
mkdir "$work/classes" "$work/generate" "$work/dex"
cd "$work/generate"
"$python" "$src/tests/fixtures.py"
"$python" "$src/tests/depth_fixtures.py"
"$python" "$src/tests/sequences.py"
"$python" -B "$src/tests/series.py"
"$python" "$src/tests/holdout.py"
"$python" "$src/tests/night.py"
"$python" "$src/tests/borders.py"
"$python" "$src/tests/demo.py"
cd "$work"
javac -source 17 -target 17 -encoding UTF-8 -cp "$android:$deps/classes.jar" -d classes \
  "$src"/app/src/main/java/cn/yingye/scan/*.java "$src"/tests/*.java
jar cf lab.jar -C classes .
"$d8" --min-api 26 --release --lib "$android" --output dex lab.jar "$deps/classes.jar"
device push dex/classes.dex "$deps"/jni/"$abi"/*.so fixtures/. motion/. holdout/. night/. "$remote/" > push.log
for test in static geometry check motion night content borders series objects focus themes occlusion active restore surface flow depth copy long stress; do
  device shell "cd '$remote' && CLASSPATH='$remote/classes.dex' app_process /system/bin cn.yingye.scan.Bench $test" > "$test.log" || {
    tail -20 "$test.log" >&2
    exit 1
  }
  grep -E '^(cases=|night |content |borders |series |objects |focus |themes |insets |occlusion PASS|surface PASS|active PASS|restore PASS|frames=|sequence |gate PASS|[0-9]+ pages|mode |different page|copy PASS|PASS |streamed )' "$test.log"
done
for pdf in example a4 longscan stress scancopy-5 scancopy-6 scancopy-7;do
  device pull "$remote/$pdf.pdf" "$pdf.pdf" >/dev/null
done
"$python" "$src/tests/validate_pdfs.py"
echo "Results in $work"
