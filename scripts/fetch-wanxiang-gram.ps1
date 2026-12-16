$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$destDir = Join-Path $repoRoot "app\src\main\assets\usr\share\rime-data"
$destFile = Join-Path $destDir "wanxiang-lts-zh-hans.gram"
$url = "https://github.com/amzxyz/rime-wanxiang-data/releases/download/LTS/wanxiang-lts-zh-hans.gram"

New-Item -ItemType Directory -Force -Path $destDir | Out-Null

if ((Test-Path $destFile) -and ((Get-Item $destFile).Length -gt 100000000)) {
    Write-Host "[Wanxiang] Already exists: $destFile ($((Get-Item $destFile).Length) bytes)"
    exit 0
}

Write-Host "[Wanxiang] Downloading wanxiang-lts-zh-hans.gram (~366 MB) from $url ..."
curl.exe -L --fail --retry 3 -o $destFile $url
Write-Host "[Wanxiang] Saved to $destFile ($((Get-Item $destFile).Length) bytes)"
