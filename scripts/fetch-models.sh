#!/usr/bin/env bash
#
# Download and SHA-256 verify the four offline ML models used by the
# tasbih-detector native module. Idempotent: existing files with the expected
# checksum are left untouched.
#
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASSETS_DIR="$ROOT/modules/tasbih-detector/android/src/main/assets"
mkdir -p "$ASSETS_DIR"

log() { printf '[models] %s\n' "$*"; }
die() { printf '[models] ERROR: %s\n' "$*" >&2; exit 1; }

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  else
    die "neither sha256sum nor shasum is available"
  fi
}

fetch_model() {
  local name="$1" url="$2" expected="$3" min_bytes="$4"
  local dest="$ASSETS_DIR/$name"

  if [ -f "$dest" ]; then
    local have
    have="$(sha256_of "$dest")"
    if [ "$have" = "$expected" ]; then
      log "$name OK (cached)"
      return 0
    fi
    log "$name checksum mismatch (got $have); re-downloading"
    rm -f "$dest"
  fi

  if ! command -v curl >/dev/null 2>&1; then
    die "curl is required to fetch $name"
  fi

  log "downloading $name ..."
  local tmp="$dest.part"
  rm -f "$tmp"
  if ! curl -fLsS --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 600 -o "$tmp" "$url"; then
    rm -f "$tmp"
    die "failed to download $name from $url"
  fi

  local size
  size="$(wc -c < "$tmp" | tr -d ' ')"
  if [ "$size" -lt "$min_bytes" ]; then
    rm -f "$tmp"
    die "$name is truncated ($size bytes < $min_bytes)"
  fi

  local got
  got="$(sha256_of "$tmp")"
  if [ "$got" != "$expected" ]; then
    rm -f "$tmp"
    die "$name checksum mismatch: expected $expected, got $got"
  fi

  mv "$tmp" "$dest"
  log "$name OK ($size bytes)"
}

fetch_model \
  face_landmarker.task \
  "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/latest/face_landmarker.task" \
  "64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff" \
  1000000

fetch_model \
  silero_vad.onnx \
  "https://github.com/snakers4/silero-vad/raw/master/src/silero_vad/data/silero_vad.onnx" \
  "f6f4407b41e05e277e7f5cfd9b9ae957b1dfe763c6076a934734c0b448e09b31" \
  500000

fetch_model \
  melspectrogram.onnx \
  "https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/melspectrogram.onnx" \
  "ba2b0e0f8b7b875369a2c89cb13360ff53bac436f2895cced9f479fa65eb176f" \
  300000

fetch_model \
  embedding_model.onnx \
  "https://github.com/dscripka/openWakeWord/releases/download/v0.5.1/embedding_model.onnx" \
  "70d164290c1d095d1d4ee149bc5e00543250a7316b59f31d056cff7bd3075c1f" \
  300000

log "all 4 models verified in $ASSETS_DIR"
