param(
    [string]$StreamlineSdkDir = ""
)
$ErrorActionPreference = "Stop"

$scriptDir = $PSScriptRoot
$srcDir = Join-Path $scriptDir "luminavk_streamline"
$buildDir = Join-Path $scriptDir "build"
$outDir = Join-Path $scriptDir "..\src\main\resources\natives\windows\x64"
$cmake = "D:\Program Files\CMake\bin\cmake.exe"

if (-not (Test-Path $cmake)) {
    throw "CMake not found at $cmake"
}

$cmakeArgs = @("-S", $srcDir, "-B", $buildDir, "-A", "x64")
if ($StreamlineSdkDir -ne "") {
    $cmakeArgs += "-DSTREAMLINE_SDK_DIR=$StreamlineSdkDir"
}

Write-Host "[LuminaVK Native] Configuring CMake..."
& $cmake @cmakeArgs
if ($LASTEXITCODE -ne 0) { throw "CMake configure failed" }

Write-Host "[LuminaVK Native] Building Release x64..."
& $cmake --build $buildDir --config Release
if ($LASTEXITCODE -ne 0) { throw "CMake build failed" }

$dll = Join-Path $buildDir "Release\luminavk_streamline.dll"
if (-not (Test-Path $dll)) {
    throw "Expected DLL not found: $dll"
}

New-Item -ItemType Directory -Force $outDir | Out-Null
Copy-Item $dll (Join-Path $outDir "luminavk_streamline.dll") -Force
Write-Host "[LuminaVK Native] Installed DLL -> $(Join-Path $outDir 'luminavk_streamline.dll')"
