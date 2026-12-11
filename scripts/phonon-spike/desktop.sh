#!/bin/bash
# Phonon spike, desktop half: speed of the released `ptts` command on this
# machine's CPU, and one WAV per English catalog voice for a listening test.
# Usage: desktop.sh OUT_DIR
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
. "$here/common.sh"
out="$(mkdir -p "$1" && cd "$1" && pwd)"
work="$(mktemp -d)"
cd "$work"

echo "::group::Machine"
lscpu | grep -E 'Model name|^CPU\(s\)|Flags' | cut -c1-200
echo "::endgroup::"

curl -sSfL --retry 3 "https://github.com/gradium-ai/xn-ptts/releases/download/v$PTTS_VERSION/ptts-$PTTS_VERSION-x86_64-unknown-linux-gnu.tar.gz" | tar xz
ptts="$work/ptts-$PTTS_VERSION-x86_64-unknown-linux-gnu/ptts"
fetch_model model

results="$out/desktop-results.txt"
: > "$results"
run() { # threads label text
  local line rss
  /usr/bin/time -f '%M' -o rss.txt "$ptts" -m model --quant q8_0 --lang en --threads "$1" -o "bench.wav" "$3" > log.txt 2>&1 || { cat log.txt; return 1; }
  line="$(grep -o 'generated.*' log.txt | tail -1)"
  rss="$(tail -1 rss.txt)"
  printf '%-8s threads=%s  %s  peak RSS %s MB\n' "$2" "$1" "$line" "$((rss / 1024))" | tee -a "$results"
}
# Warm the page cache first.
"$ptts" -m model --quant q8_0 --lang en -o warm.wav "$SHORT" > /dev/null 2>&1
for t in 1 2 4; do
  run "$t" short "$SHORT"
  run "$t" reply "$SENTENCE"
done

echo "::group::Voice samples"
mkdir -p "$out/voices"
curl -sSfL --retry 3 -o voices.jsonl "https://huggingface.co/gradium/phonon-voices/resolve/main/voices.jsonl"
python3 -c '
import json, sys
for line in open("voices.jsonl"):
    v = json.loads(line)
    if v.get("language") == "en":
        print("\t".join([v["name"], v.get("locale") or "", v.get("gender") or "character", (v.get("description") or "").replace("\t", " ")]))
' > en-voices.tsv
cp en-voices.tsv "$out/voices/voices.tsv"
"$ptts" -m model --quant q8_0 --lang en -o "$out/voices/00-default.wav" "$SENTENCE" > /dev/null 2>&1
while IFS=$'\t' read -r name locale gender desc; do
  file="$out/voices/$(echo "$locale-$gender-$name" | tr ' A-Z' '_a-z').wav"
  if "$ptts" -m model --quant q8_0 --lang en --voice "$name" -o "$file" "$SENTENCE" > log.txt 2>&1; then
    echo "ok   $name"
  else
    echo "FAIL $name: $(tail -1 log.txt)"
  fi
done < en-voices.tsv
echo "::endgroup::"

# Small copies for listening, packed so they can be carried out of the log too.
if command -v ffmpeg > /dev/null; then
  mkdir -p "$out/voices-opus"
  for w in "$out"/voices/*.wav; do
    ffmpeg -loglevel error -y -i "$w" -c:a libopus -b:a 32k "$out/voices-opus/$(basename "${w%.wav}").ogg"
  done
  tar czf "$out/voices-opus.tgz" -C "$out" voices-opus voices/voices.tsv
  echo "::group::voices-opus.tgz base64 ($(stat -c %s "$out/voices-opus.tgz") bytes)"
  echo "BEGIN-VOICES-B64"
  base64 -w0 "$out/voices-opus.tgz"; echo
  echo "END-VOICES-B64"
  echo "::endgroup::"
fi

echo "::group::Desktop results"
cat "$results"
echo "::endgroup::"
