#!/bin/bash
# Phonon spike, Android half: runs the `bench` example built for x86_64
# Android on the CI emulator. Usage: emulator.sh KIT_DIR (holds bench-x86_64
# and model/), writes KIT_DIR/emulator-results.txt.
set -euo pipefail
kit="$1"
adb push "$kit/bench-x86_64" /data/local/tmp/ptts-bench > /dev/null
adb push "$kit/model" /data/local/tmp/ > /dev/null
adb shell chmod 755 /data/local/tmp/ptts-bench
adb shell getprop ro.product.cpu.abi
. "$(dirname "$0")/common.sh"
: > "$kit/emulator-results.txt"
for t in 2 4; do
  echo "== threads=$t ==" | tee -a "$kit/emulator-results.txt"
  adb shell "cd /data/local/tmp && ./ptts-bench --model model/model.q8.gguf --config model/config.json --voice model/default-voice.safetensors --quant q8 --lang en --threads $t --iters 5 --input \"$SENTENCE\"" 2>&1 | tee -a "$kit/emulator-results.txt"
done
