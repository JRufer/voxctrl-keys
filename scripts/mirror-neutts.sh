#!/usr/bin/env bash
# Makes the public copy of NeuTTS Mini 1 that the app downloads
# (NeuTts.MODEL_REPO, docs/on-device.md). Run once, by the owner of the copy:
#
#   1. Agree to the terms at https://huggingface.co/neuphonic/neutts-mini-1
#   2. pip install -U huggingface_hub && hf auth login     (a token that can write)
#   3. scripts/mirror-neutts.sh [JRufer/neutts-mini-1]
#
# The files are Neuphonic's, unchanged, and are checked against the checksums
# pinned in the app before anything is uploaded. The NeuTTS Open License 1.1
# allows copies that carry the licence and notices, which go with them.
set -euo pipefail

repo="${1:-JRufer/neutts-mini-1}"
from=neuphonic/neutts-mini-1
root="$(cd "$(dirname "$0")/.." && pwd)"
dir="$(mktemp -d)"
trap 'rm -rf "$dir"' EXIT

files=(neutts-backbone-q8_0.gguf neutts-decoder-q8_0.gguf neutts-voice-encoder-q8_0.gguf
  config.json LICENSE THIRD_PARTY_NOTICES.md licenses/Apache-2.0.txt)
hf download "$from" "${files[@]}" --local-dir "$dir"
rm -rf "$dir/.cache"

for f in "${files[@]:0:3}"; do
  want="$(grep -F "\"$f\"" "$root/core/src/main/kotlin/ai/voxctrl/keys/core/NeuTts.kt" | grep -oE '[0-9a-f]{64}')"
  got="$(sha256sum "$dir/$f" | cut -d' ' -f1)"
  [ -n "$want" ] && [ "$want" = "$got" ] || { echo "$f is $got; the app expects ${want:-nothing}" >&2; exit 1; }
done

cat > "$dir/README.md" <<CARD
---
license: other
license_name: neutts-open-license-1.1
license_link: LICENSE
base_model: $from
pipeline_tag: text-to-speech
---

# NeuTTS Mini 1, copied for VoxCtrl Keys

An unofficial copy of the processor files of
[NeuTTS Mini 1](https://huggingface.co/$from) by
[Neuphonic](https://neuphonic.com), unchanged, for the Android keyboard
[VoxCtrl Keys](https://github.com/JRufer/voxctrl-keys) to download. Not made
or endorsed by Neuphonic: for anything else, use theirs.

Under the [NeuTTS Open License 1.1](LICENSE), Copyright 2025-2026 Neuphonic
Limited: commercial use by an organization with a yearly revenue of
US\$1 million or more needs a license from Neuphonic. The voice encoder is
under Apache 2.0; see [the notices](THIRD_PARTY_NOTICES.md). Only clone a
voice with the speaker's permission.
CARD

hf repos create "$repo" --repo-type model --exist-ok
hf upload "$repo" "$dir" . --commit-message "NeuTTS Mini 1's processor files, unchanged"
echo "Done: https://huggingface.co/$repo"
