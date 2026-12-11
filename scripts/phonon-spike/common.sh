# Shared by the Phonon spike scripts: which runtime and model are measured.
PTTS_VERSION=0.8.5
MODEL_REPO=gradium/phonon-31m-en
# The commit ptts 0.8.5 pins as its default model.
MODEL_REV=92741c5b07d085ff840e26fea8ce43110b87852f
MODEL_FILES="config.json tokenizer.json model.q8.gguf default-voice.safetensors"
# A typical agent reply: numbers, a time, a question.
SENTENCE="I found three meetings on your calendar tomorrow. The first one starts at 9:30 with the design team, and it should take about forty-five minutes. Want me to move anything?"
SHORT="Done. I sent it to Sarah."

fetch_model() {
  mkdir -p "$1"
  for f in $MODEL_FILES; do
    curl -sSfL --retry 3 -o "$1/$f" "https://huggingface.co/$MODEL_REPO/resolve/$MODEL_REV/$f"
  done
  ls -la "$1"
}
