# one time setup: venv + packages + downloads
# run: powershell -ExecutionPolicy Bypass -File scripts\setup.ps1
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not (Test-Path "vision_tracker\.venv")) {
    python -m venv vision_tracker\.venv
}
& vision_tracker\.venv\Scripts\python.exe -m pip install --upgrade pip
& vision_tracker\.venv\Scripts\python.exe -m pip install -r vision_tracker\requirements.txt
& vision_tracker\.venv\Scripts\python.exe scripts\download_assets.py
Write-Host "Setup done. Start the app with:  .\gradlew run"
