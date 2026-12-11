#!/bin/bash
# Phonon speed on a real phone. Plug the phone in with USB debugging on, then
# run this from the unzipped "phonon-fold-kit" folder:   ./fold-bench.sh
# It copies the benchmark and the 65 MB model to /data/local/tmp, runs it with
# 1, 2, 4 and 6 threads, prints the timings, and deletes what it copied.
set -euo pipefail
cd "$(dirname "$0")"
. ./common.sh
adb get-state > /dev/null
echo "Phone: $(adb shell getprop ro.product.model) ($(adb shell getprop ro.soc.model))"
adb push bench-arm64 /data/local/tmp/ptts-bench > /dev/null
adb push model /data/local/tmp/ > /dev/null
adb shell chmod 755 /data/local/tmp/ptts-bench
for t in 1 2 4 6; do
  echo "== threads=$t =="
  adb shell "cd /data/local/tmp && ./ptts-bench --model model/model.q8.gguf --config model/config.json --voice model/default-voice.safetensors --quant q8 --lang en --threads $t --iters 5 --input \"$SENTENCE\""
done 2>&1 | tee fold-results.txt
adb shell rm -rf /data/local/tmp/ptts-bench /data/local/tmp/model
echo "Saved to fold-results.txt. Paste it into the thread."
