#!/usr/bin/env bash
# Builds libvoxneutts.so (NeuTTS and its JNI layer) and the files it needs in
# the APK. Run by the app's build (app/build.gradle.kts, buildVoxneutts).
#
#   ANDROID_NDK=<ndk> native/voxneutts/build.sh <work> <jni out> <assets out> <abi>...
#
# <abi> is arm64-v8a, x86_64, or host (this computer, for trying the layer).
# ICU, which NeuTTS reads numbers and dates with, is built once per ABI into
# <work>/icu and kept. Needs git, cmake, make, curl, unzip, python3 and a C++
# compiler for this computer.
set -euo pipefail

TAG=v2.0.1
COMMIT=508ae30ef672c0c523365d1671fbbd29851ada4d

here="$(cd "$(dirname "$0")" && pwd)"
[ $# -ge 4 ] || { sed -n '2,12p' "$0" >&2; exit 2; }
mkdir -p "$1" "$2" "$3"
work="$(cd "$1" && pwd)" jni="$(cd "$2" && pwd)" assets="$(cd "$3" && pwd)"
shift 3
cmake="${CMAKE:-cmake}"
command -v "$cmake" >/dev/null || cmake=cmake
api=29

src="$work/neutts-$TAG"
if [ "$(git -C "$src" rev-parse HEAD 2>/dev/null || true)" != "$COMMIT" ]; then
  rm -rf "$src"
  git -c advice.detachedHead=false clone --quiet --depth 1 --branch "$TAG" https://github.com/neuphonic/neutts.git "$src"
  at="$(git -C "$src" rev-parse HEAD)"
  [ "$at" = "$COMMIT" ] || { echo "neutts $TAG is $at, expected $COMMIT" >&2; rm -rf "$src"; exit 1; }
fi
git -C "$src" submodule --quiet update --init --depth 1 runtime/third_party/ggml

# ICU's build also makes tools for this computer, with clang unless told otherwise.
if ! command -v clang >/dev/null; then export CC="${CC:-gcc}" CXX="${CXX:-g++}"; fi
export ICU_WORK_DIR="$work/icu" ANDROID_API=$api

for abi in "$@"; do
  toolchain=()
  case "$abi" in
    arm64-v8a) icu=android-arm64
      # The CPU floor of the app's other native libraries (NeuVoice.supported checks it).
      toolchain+=(-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16) ;;
    x86_64) icu=android-x86_64 ;;
    host) icu=linux ;;
    *) echo "Unknown ABI: $abi" >&2; exit 2 ;;
  esac
  if [ "$abi" != host ]; then
    toolchain+=(-DCMAKE_TOOLCHAIN_FILE="${ANDROID_NDK:?set ANDROID_NDK}/build/cmake/android.toolchain.cmake"
      -DANDROID_ABI="$abi" -DANDROID_PLATFORM=$api -DANDROID_STL=c++_static)
  fi
  if [ ! -f "$ICU_WORK_DIR/$icu-trimmed/lib/libicudata.a" ]; then
    "$src/runtime/src/runtime/text/icu/build_icu.sh" --target "$icu"
  fi
  build="$work/build-$abi"
  env -u CC -u CXX "$cmake" -S "$here" -B "$build" -DCMAKE_BUILD_TYPE=Release -DNEUTTS_DIR="$src" \
    -DNORMALISER_ICU_PREFIX="$ICU_WORK_DIR/$icu-trimmed" ${toolchain[@]+"${toolchain[@]}"}
  "$cmake" --build "$build" --target voxneutts --parallel "$(getconf _NPROCESSORS_ONLN)"
  mkdir -p "$jni/$abi"
  cp "$build/libvoxneutts.so" "$jni/$abi/"
  if [ "$abi" != host ]; then
    strip="$(echo "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip)"
    "$strip" --strip-unneeded "$jni/$abi/libvoxneutts.so"
  fi
  data="$build/neutts-data"
done

# The number and acronym lists, the built-in voices of the languages built
# in, and the licences that have to travel with all of it.
rm -rf "$assets/neutts"
mkdir -p "$assets/neutts/voices"
cp -R "$data" "$assets/neutts/data"
for v in amelia oscar jonas lucia camille lena felix carmen diego chloe louis giulia marco minji junho rafael beatriz; do
  cp "$src/neutts/voices/$v.mtv" "$assets/neutts/voices/"
done
cp "$src/neutts/voices/VOICES.md" "$assets/neutts/voices/"
cp "$src/LICENSE" "$assets/neutts/LICENSE.txt"
cp "$src/runtime/THIRD_PARTY_NOTICES.md" "$assets/neutts/"
cp -R "$src/runtime/licenses" "$assets/neutts/licenses"
