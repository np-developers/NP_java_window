<#
.SYNOPSIS
  Builds the NPJAVA Windows installer (.msi) with a bundled full JDK. Run on Windows.

.DESCRIPTION
  1. Runs the core tests (unless -SkipTests) and builds the application jars with Gradle.
  2. Takes the full JDK that is already installed on this PC (-JdkHome, default: Temurin 25) as the JDK to bundle.
     Nothing is downloaded.
  3. jpackage --type app-image : launcher + trimmed Java runtime for the JavaFX app itself.
  4. Copies the FULL JDK into <app>\jdk (this is what compiles and runs user programs) and verifies that
     jdk\bin\javac.exe and jdk\bin\java.exe actually execute.
  5. jpackage --type msi : wraps that verified image into an installer in dist\.

  Prerequisites: Windows 10/11 x64, JDK 21 (JAVA_HOME or PATH) providing jpackage, and WiX Toolset 3.x
  (candle.exe / light.exe on PATH) which jpackage needs for installers.
#>
[CmdletBinding()]
param(
    [string]$JdkHome = "C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot",
    [string]$AppVersion = "1.0.0",
    [switch]$SkipTests
)
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root

function Invoke-Checked([string]$what, [scriptblock]$cmd) {
    & $cmd
    if ($LASTEXITCODE -ne 0) { throw "$what failed with exit code $LASTEXITCODE" }
}

# ---- prerequisites
$jpackage = if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME\bin\jpackage.exe")) { "$env:JAVA_HOME\bin\jpackage.exe" } else { (Get-Command jpackage.exe -ErrorAction Stop).Source }
foreach ($tool in "candle.exe", "light.exe") {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw "WiX Toolset 3.x not found ($tool missing from PATH). Install it, see README." }
}
Write-Host "jpackage: $jpackage"

# ---- 1. build + test
[string[]]$tasks = if ($SkipTests) { ":ui:installDist" } else { ":core:selfTest", ":ui:installDist" }
Invoke-Checked "Gradle build" { & "$root\gradlew.bat" @tasks }
$lib = Join-Path $root "ui\build\install\npjava\lib"
$mainJar = (Get-ChildItem $lib -Filter "npjava-*.jar" | Select-Object -First 1).Name
if (-not $mainJar) { throw "Application jar not found in $lib" }

# ---- 2. JDK to bundle (the one installed on this PC)
$jdkHome = $JdkHome
if (-not (Test-Path (Join-Path $jdkHome "bin\javac.exe"))) {
    throw "No full JDK at '$jdkHome' (bin\javac.exe is missing). Install it or pass -JdkHome <folder>."
}
Write-Host "Bundling JDK: $jdkHome"

# ---- 3. app image
$image = Join-Path $root "build\image"
if (Test-Path $image) { Remove-Item -Recurse -Force $image }
Invoke-Checked "jpackage app-image" {
    & $jpackage --type app-image --name NPJAVA --app-version $AppVersion --vendor "NPJAVA" `
        --input $lib --main-jar $mainJar --main-class com.npjava.ui.Launcher `
        --icon "$PSScriptRoot\npjava.ico" --dest $image `
        --add-modules "java.desktop,java.logging,java.prefs,java.xml,jdk.unsupported,java.net.http,java.sql,java.compiler,java.management,java.naming,java.scripting,java.rmi,jdk.httpserver" `
        --java-options "-Dfile.encoding=UTF-8"
}
$app = Join-Path $image "NPJAVA"

# ---- 4. full JDK next to the launcher, then prove it works
Copy-Item -Recurse -Force $jdkHome (Join-Path $app "jdk")
foreach ($exe in "javac.exe", "java.exe") {
    $p = Join-Path $app "jdk\bin\$exe"
    if (-not (Test-Path $p)) { throw "Bundled JDK is missing bin\$exe" }
}
Invoke-Checked "bundled javac -version" { & (Join-Path $app "jdk\bin\javac.exe") -version }
Invoke-Checked "bundled java -version"  { & (Join-Path $app "jdk\bin\java.exe") -version }
Copy-Item "$root\THIRD_PARTY_NOTICES.md" $app -Force

# Microsoft Visual C++ runtime DLLs next to NPJAVA.exe ("app-local" copy, allowed by Microsoft): JavaFX's native
# libraries need them, and a clean PC that never installed the "Visual C++ Redistributable" would not start the app.
# They are taken from this PC's 64-bit System32 (a 32-bit PowerShell sees SysWOW64 there, so it uses Sysnative).
$sys64 = if ([Environment]::Is64BitProcess) { Join-Path $env:SystemRoot "System32" } else { Join-Path $env:SystemRoot "Sysnative" }
foreach ($dll in "vcruntime140.dll", "vcruntime140_1.dll", "msvcp140.dll") {
    $src = Join-Path $sys64 $dll
    if (Test-Path $src) { Copy-Item $src $app -Force } else { Write-Warning "$dll not found in $sys64, not bundled" }
}

# ---- 4b. portable copy: the finished app as a plain folder (dist\NPJAVA\NPJAVA.exe), no installer needed.
#          Made BEFORE the installer, so it is there even when Windows blocks the .msi (error 1603, Smart App Control).
$dist = Join-Path $root "dist"
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$portable = Join-Path $dist "NPJAVA"
if (Test-Path $portable) { Remove-Item -Recurse -Force $portable }
Copy-Item -Recurse -Force $app $portable
@"
NPJAVA (portable)
=================
1. Unzip the WHOLE zip first (right click > Extract All). Do not start NPJAVA.exe from inside the zip.
2. Start NPJAVA.exe. Nothing has to be installed; Java is included.
3. Needs Windows 10 or 11, 64-bit.

If Windows says "Windows protected your PC": click "More info", then "Run anyway".
(The program is not digitally signed yet.) If your PC uses "Smart App Control" and blocks it with no
"Run anyway" button, that setting has to be turned off for this program to start.
"@ | Set-Content -Encoding UTF8 (Join-Path $portable "READ ME FIRST.txt")
Write-Host "Portable app: $portable\NPJAVA.exe"

# ---- 5. installer (.msi)
Invoke-Checked "jpackage msi" {
    & $jpackage --type msi --app-image $app --name NPJAVA --app-version $AppVersion --vendor "NPJAVA" `
        --win-menu --win-shortcut --win-dir-chooser `
        --win-upgrade-uuid "3aaef7e5-6b07-4512-8715-1c36601886fc" --dest $dist
}
$msi = Get-ChildItem $dist -Filter "NPJAVA-*.msi" | Sort-Object LastWriteTime -Descending | Select-Object -First 1
Write-Host ""
Write-Host "Installer: $($msi.FullName)  ($([math]::Round($msi.Length / 1MB)) MB)"
