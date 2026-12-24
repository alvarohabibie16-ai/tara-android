#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

readonly SHERPA_VERSION="1.12.20"
readonly SHERPA_AAR_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-${SHERPA_VERSION}.aar"
readonly SHERPA_AAR_SHA256="e3905b1258b577d8d374db798618602ceaaff5805cbf9b356ab25267cd98144d"
readonly MODEL_NAME="sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01"
readonly MODEL_ARCHIVE_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/${MODEL_NAME}.tar.bz2"
readonly MODEL_ARCHIVE_SHA256="f170013b4716e41b62b9bfd809687c207cef798ef9bc6534d524e17af9b6561a"

aar_archive="$(mktemp)"
model_archive="$(mktemp)"
trap 'rm -f -- "$aar_archive" "$model_archive"' EXIT

mkdir -p app/libs app/src/main/assets/kws

echo "Downloading sherpa-onnx ${SHERPA_VERSION} Android library..."
curl --fail --location --silent --show-error --retry 3 "$SHERPA_AAR_URL" --output "$aar_archive"
echo "${SHERPA_AAR_SHA256}  ${aar_archive}" | sha256sum --check
install -m 0644 "$aar_archive" app/libs/sherpa-onnx.aar

echo "Downloading the verified GigaSpeech keyword-spotting model..."
curl --fail --location --silent --show-error --retry 3 "$MODEL_ARCHIVE_URL" --output "$model_archive"
echo "${MODEL_ARCHIVE_SHA256}  ${model_archive}" | sha256sum --check

tar -xjf "$model_archive" \
    -C app/src/main/assets/kws \
    --no-same-owner \
    "${MODEL_NAME}/encoder-epoch-12-avg-2-chunk-16-left-64.onnx" \
    "${MODEL_NAME}/decoder-epoch-12-avg-2-chunk-16-left-64.onnx" \
    "${MODEL_NAME}/joiner-epoch-12-avg-2-chunk-16-left-64.onnx" \
    "${MODEL_NAME}/tokens.txt" \
    "${MODEL_NAME}/keywords.txt"

python3 - "$MODEL_NAME" <<'PY'
from pathlib import Path
import sys

model_dir = Path("app/src/main/assets/kws") / sys.argv[1]
required_files = (
    "encoder-epoch-12-avg-2-chunk-16-left-64.onnx",
    "decoder-epoch-12-avg-2-chunk-16-left-64.onnx",
    "joiner-epoch-12-avg-2-chunk-16-left-64.onnx",
    "tokens.txt",
    "keywords.txt",
)
for name in required_files:
    path = model_dir / name
    if not path.is_file() or path.stat().st_size == 0:
        raise SystemExit(f"Required model file is missing or empty: {path}")

vocabulary = {
    line.rsplit(maxsplit=1)[0]
    for line in (model_dir / "tokens.txt").read_text(encoding="utf-8").splitlines()
    if line.strip()
}
wake_word_tokens = ("▁HE", "Y", "▁TA", "RA")
missing = [token for token in wake_word_tokens if token not in vocabulary]
if missing:
    raise SystemExit(f"Wake-word token sequence is absent from model vocabulary: {missing}")

print("Model files and Hey TARA BPE token sequence verified.")
PY
