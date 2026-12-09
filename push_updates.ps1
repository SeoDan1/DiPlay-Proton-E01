param(
    [string]$RepoUrl = "",
    [string]$Message = "Integrate userspace USB Bluetooth dongle stack via UsbAdapterRoute"
)

$ErrorActionPreference = "Stop"
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)

Write-Host "=== 1. Checking Git Remote ===" -ForegroundColor Cyan
$originUrl = (git remote get-url origin 2>$null)
if (-not $originUrl -or $originUrl -match "MarioZero99/DiPlay-Geely-E01") {
    if (-not $RepoUrl) {
        $RepoUrl = Read-Host "origin points to upstream ($originUrl). Paste your GitHub repo URL"
    }
    if ([string]::IsNullOrWhiteSpace($RepoUrl)) {
        throw "A valid GitHub repository URL is required."
    }
    if ($originUrl) {
        git remote set-url origin $RepoUrl.Trim()
    } else {
        git remote add origin $RepoUrl.Trim()
    }
    $originUrl = (git remote get-url origin)
}
Write-Host "Remote origin: $originUrl" -ForegroundColor Green

Write-Host "`n=== 2. Verifying GitHub Actions Build Workflow ===" -ForegroundColor Cyan
$workflowDir = ".github\workflows"
$workflowFile = Join-Path $workflowDir "build-apk.yml"
if (-not (Test-Path $workflowFile)) {
    New-Item -ItemType Directory -Force -Path $workflowDir | Out-Null
    $yaml = @"
name: Build DiPlay Proton X50 APK

on:
  push:
    branches: [ "**" ]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout repository
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Setup Android SDK & NDK r25c
        uses: android-actions/setup-android@v4
        with:
          ndk: '25.2.9519653'

      - name: Grant execute permission for gradlew
        run: chmod +x gradlew

      - name: Build Debug APK
        run: ./gradlew :mobile:assembleDebug --stacktrace

      - name: Upload Built APK
        uses: actions/upload-artifact@v4
        with:
          name: DiPlay-ProtonX50-debug
          path: "mobile/build/outputs/apk/debug/*.apk"
"@
    [System.IO.File]::WriteAllText((Join-Path (Get-Location) $workflowFile), $yaml, $utf8NoBom)
    Write-Host "Created $workflowFile" -ForegroundColor Green
} else {
    Write-Host "Found existing $workflowFile" -ForegroundColor Green
}

Write-Host "`n=== 3. Staging & Committing Changes ===" -ForegroundColor Cyan
$pending = git status --porcelain
if ($pending) {
    git status -s
    git add -A
    git commit -m $Message
    if ($LASTEXITCODE -ne 0) { throw "git commit failed." }
} else {
    Write-Host "Working tree clean; pushing existing commits." -ForegroundColor Yellow
}

Write-Host "`n=== 4. Pushing to GitHub ===" -ForegroundColor Cyan
git push -u origin HEAD
if ($LASTEXITCODE -ne 0) { throw "git push failed. Check your GitHub login or repository URL." }

$webUrl = $originUrl -replace '\.git$', ''
Write-Host "`nPush complete! Open Actions to download your APK:" -ForegroundColor Green
Write-Host "$webUrl/actions" -ForegroundColor White