#!/usr/bin/env bash
#
# Downloads the PaddleOCR PP-OCRv5 mobile ONNX models into the app's *debug* assets.
# These binaries are not committed to the repository. Debug builds can bundle them so offline
# OCR works without downloading; release builds never include this directory (they fetch the
# models at runtime). Without them the app builds and runs normally, just with OCR disabled.
#
# Usage:  ./scripts/download_ocr_models.sh
#
set -euo pipefail

BASE="https://huggingface.co/PaddlePaddle"
DEST="$(cd "$(dirname "$0")/.." && pwd)/app/src/debug/assets/models/ocr"

mkdir -p "$DEST/det" "$DEST/rec"

echo "Downloading detection model (PP-OCRv5_mobile_det, ~4.8 MB)..."
curl -fL "$BASE/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx" -o "$DEST/det/inference.onnx"

echo "Downloading recognition model (PP-OCRv5_mobile_rec, ~16.5 MB)..."
curl -fL "$BASE/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx" -o "$DEST/rec/inference.onnx"

echo "Downloading recognition config (character dictionary)..."
curl -fL "$BASE/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.yml" -o "$DEST/rec/inference.yml"

echo "Done. Models written to $DEST"
