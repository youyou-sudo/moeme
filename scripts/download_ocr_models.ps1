# Downloads the PaddleOCR PP-OCRv5 mobile ONNX models into the app's *debug* assets.
# These binaries are not committed to the repository. Debug builds can bundle them so offline
# OCR works without downloading; release builds never include this directory (they fetch the
# models at runtime). Without them the app builds and runs normally, just with OCR disabled.
#
# Usage:  ./scripts/download_ocr_models.ps1
#
$ErrorActionPreference = "Stop"

$Base = "https://huggingface.co/PaddlePaddle"
$Root = Split-Path -Parent $PSScriptRoot
$Dest = Join-Path $Root "app/src/debug/assets/models/ocr"

New-Item -ItemType Directory -Force -Path (Join-Path $Dest "det"), (Join-Path $Dest "rec") | Out-Null

function Get-OcrModel($Url, $OutFile) {
    Write-Host "Downloading $Url"
    Invoke-WebRequest -Uri $Url -OutFile $OutFile
}

Get-OcrModel "$Base/PP-OCRv5_mobile_det_onnx/resolve/main/inference.onnx" (Join-Path $Dest "det/inference.onnx")
Get-OcrModel "$Base/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.onnx" (Join-Path $Dest "rec/inference.onnx")
Get-OcrModel "$Base/PP-OCRv5_mobile_rec_onnx/resolve/main/inference.yml" (Join-Path $Dest "rec/inference.yml")

Write-Host "Done. Models written to $Dest"
