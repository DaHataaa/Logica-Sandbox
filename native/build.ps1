param(
    [string]$JdkHome = 'C:\Program Files\Java\latest\jdk-27',
    [string]$Cpu = 'znver1'
)
$ErrorActionPreference = 'Stop'
$nativeRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectRoot = Split-Path -Parent $nativeRoot

function Find-Zig {
    $candidates = @(
        (Join-Path $nativeRoot '_pydeps\ziglang\zig.exe'),
        (Join-Path (Split-Path -Parent $projectRoot) 'Logica-Sandbox-Native\_pydeps\ziglang\zig.exe'),
        (Join-Path $projectRoot '..\Logica-Sandbox-Native\_pydeps\ziglang\zig.exe')
    )
    foreach ($c in $candidates) {
        $resolved = [System.IO.Path]::GetFullPath($c)
        if (Test-Path $resolved) { return $resolved }
    }
    $cmd = Get-Command zig -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Zig not found. Install with: python -m pip install --target `"$nativeRoot\_pydeps`" ziglang"
}

$zig = Find-Zig
$src = Join-Path $nativeRoot 'src\logiccore.cpp'
if (-not (Test-Path $src)) { throw "Source not found: $src" }
$jniInc = Join-Path $JdkHome 'include'
if (-not (Test-Path (Join-Path $jniInc 'jni.h'))) { throw "jni.h not found in $jniInc" }

$buildDir = Join-Path $nativeRoot 'build'
New-Item -ItemType Directory -Force -Path $buildDir | Out-Null
$outDll = Join-Path $buildDir 'logiccore.dll'

& $zig c++ -target x86_64-windows-gnu "-mcpu=$Cpu" -O3 -funroll-loops -shared `
    -fno-exceptions -fno-rtti -fomit-frame-pointer `
    -I $jniInc `
    -I (Join-Path $JdkHome 'include\win32') `
    -o $outDll $src
if ($LASTEXITCODE -ne 0) { throw "Native build failed ($LASTEXITCODE)" }

$visibleDir = Join-Path $nativeRoot 'windows-x64'
New-Item -ItemType Directory -Force -Path $visibleDir | Out-Null
Copy-Item -Force $outDll (Join-Path $visibleDir 'logiccore.dll')
Write-Output ("Built: " + $outDll + " (" + (Get-Item $outDll).Length + " bytes)")
Write-Output ("Copied to: " + (Join-Path $visibleDir 'logiccore.dll'))

$resDir = Join-Path $projectRoot 'src\main\resources\native\windows-x64'
New-Item -ItemType Directory -Force -Path $resDir | Out-Null
Copy-Item -Force $outDll (Join-Path $resDir 'logiccore.dll')
Write-Output ("Built: " + $outDll + " (" + (Get-Item $outDll).Length + " bytes)")
Write-Output ("Copied to: " + (Join-Path $resDir 'logiccore.dll'))

# Если проект уже собирался Maven/IDEA — обновляем DLL и в target/classes
$classesDir = Join-Path $projectRoot 'target\classes'
if (Test-Path $classesDir) {
    $classesNative = Join-Path $classesDir 'native\windows-x64'
    New-Item -ItemType Directory -Force -Path $classesNative | Out-Null
    Copy-Item -Force $outDll (Join-Path $classesNative 'logiccore.dll')
    Write-Output ("Copied to: " + (Join-Path $classesNative 'logiccore.dll'))
}
