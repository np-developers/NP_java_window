# NPJAVA update: builds the new version from the zip in Downloads, installs it, keeps only the newest installer.
#   -NoInstall   MSI install nahi karta (purana app uninstall nahi hota); sirf build + Desktop par files + portable app chalata hai.
#                Jab Windows (Smart App Control) MSI ko block kare, tab ye use karo.
param([switch]$UseExisting, [switch]$NoInstall)
$ErrorActionPreference = "Stop"
$dir  = "C:\NPJAVA-Windows"
$down = Join-Path $env:USERPROFILE "Downloads"
$log  = Join-Path $env:USERPROFILE "npjava-install.log"
$jdk25 = "C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot"   # this JDK is bundled into the installer
$zip  = Get-ChildItem $down -Filter "NPJAVA-Windows*.zip" -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1

if (-not (Test-Path "$jdk25\bin\javac.exe")) { throw "JDK 25 nahi mila: $jdk25  (bin\javac.exe missing). Path sahi karo ya JDK 25 install karo." }

# purane app / installer process band karo
Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.ProcessName -like "NPJAVA*" -or ($_.Path -and $_.Path -like "$dir\*") } | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 1
if (Test-Path "$dir\gradlew.bat") { try { & "$dir\gradlew.bat" --stop | Out-Null } catch { } }

if ($zip) {
    if (Test-Path $dir) { Remove-Item $dir -Recurse -Force }
    Expand-Archive $zip.FullName -DestinationPath "C:\"
} elseif (-not $UseExisting) {
    throw "Downloads me naya NPJAVA-Windows*.zip nahi mili. Naya zip Downloads me rakho (purane source se hi build karna ho to -UseExisting ke saath chalao)."
} elseif (-not (Test-Path "$dir\gradlew.bat")) {
    throw "$dir me source nahi hai"
} else {
    Write-Warning "Zip nahi li, purane $dir source se build ho raha hai (naye changes nahi aayenge)"
}
if (-not (Test-Path "$dir\gradlew.bat")) { throw "Zip ke andar NPJAVA-Windows folder nahi mila" }
Set-Location $dir
Write-Host ("Source check - dark.css: " + (Get-Content "$dir\ui\src\main\resources\com\npjava\ui\dark.css" -TotalCount 1))

$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot"   # jpackage / Gradle
$env:Path = "$env:JAVA_HOME\bin;$env:Path"

# version: har run par counter +1 (file me save), koi date/limit nahi. Format 1.<hi>.<lo>
$counterFile = Join-Path $env:USERPROFILE ".npjava-build-number"
$n = 7000
if (Test-Path $counterFile) { $n = [int](Get-Content $counterFile -ErrorAction SilentlyContinue | Select-Object -First 1) + 1; if ($n -lt 7000) { $n = 7000 } }
Set-Content $counterFile $n
$ver = "{0}.{1}.{2}" -f (1 + [math]::Floor($n / 16777216)), ([math]::Floor($n / 65536) % 256), ($n % 65536)
Write-Host "Build version: $ver   (bundled JDK: $jdk25)"

powershell -ExecutionPolicy Bypass -File scripts\build-installer.ps1 -SkipTests -AppVersion $ver -JdkHome $jdk25
if ($LASTEXITCODE -ne 0) { throw "BUILD FAILED. Error ki pehli 20 'error:' lines mujhe bhejo." }

$msi = Get-ChildItem "$dir\dist\NPJAVA-*.msi" | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $msi) { throw "MSI nahi bana." }

# ---- Desktop\NPJAVA-Installer: sabse naya .msi + portable .zip (dusron ko dene ke liye).
#      Install se PEHLE bana lete hain, taaki install fail ho tab bhi ye files mil jaayein.
$portable = "$dir\dist\NPJAVA"
if (-not (Test-Path "$portable\NPJAVA.exe")) { throw "Portable app nahi bana ($portable\NPJAVA.exe missing)." }
$out = Join-Path ([Environment]::GetFolderPath("Desktop")) "NPJAVA-Installer"
New-Item -ItemType Directory -Force -Path $out | Out-Null
Copy-Item $msi.FullName $out -Force
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zipName = "NPJAVA-$ver-portable.zip"
$zipOut = Join-Path $out $zipName
if (Test-Path $zipOut) { Remove-Item $zipOut -Force }
Write-Host "Portable zip ban rahi hai (1-2 minute lag sakte hain)..."
[System.IO.Compression.ZipFile]::CreateFromDirectory($portable, $zipOut, [System.IO.Compression.CompressionLevel]::Optimal, $true)
Get-ChildItem $out -File -ErrorAction SilentlyContinue | Where-Object { $_.Name -ne $msi.Name -and $_.Name -ne $zipName } | Remove-Item -Force -ErrorAction SilentlyContinue
Write-Host "Dene ke liye (install nahi chahiye): $zipOut  ($([math]::Round((Get-Item $zipOut).Length / 1MB)) MB)"
Write-Host "Installer (.msi):                    $out\$($msi.Name)"

# portable app ko apne PC par chalane ke liye (MSI fail ho ya -NoInstall ho)
function Start-Portable {
    $dest = Join-Path $env:LOCALAPPDATA "NPJAVA-Portable"
    if (Test-Path $dest) { Remove-Item $dest -Recurse -Force -ErrorAction SilentlyContinue }
    Copy-Item -Recurse -Force $portable $dest
    Write-Host "Portable app: $dest\NPJAVA.exe"
    Start-Process "$dest\NPJAVA.exe"
}

$exit = $null
if ($NoInstall) {
    Write-Host "-NoInstall: MSI install nahi kar raha, portable app chala raha hoon."
    Start-Portable
} else {
# purana NPJAVA pehle uninstall karo (admin prompt aayega), taaki "another version already installed" na aaye
$keys = "HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*", "HKLM:\Software\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*", "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*"
$olds = Get-ItemProperty $keys -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -eq "NPJAVA" -and $_.PSChildName -match '^\{.*\}$' }
foreach ($o in $olds) {
    Write-Host "Purana NPJAVA ($($o.DisplayVersion)) uninstall ho raha hai..."
    Start-Process msiexec.exe -ArgumentList "/x", $o.PSChildName, "/qb", "/norestart" -Verb RunAs -Wait
}

Write-Host "Installer chal raha hai: $($msi.Name)   version $ver   log: $log"
$p = Start-Process msiexec.exe -ArgumentList "/i", "`"$($msi.FullName)`"", "/L*v", "`"$log`"" -Wait -PassThru
$exit = $p.ExitCode
Write-Host "Installer exit code: $($p.ExitCode)   (0 = theek, 1602 = cancel, 1603 = fail, 1618 = dusra install chal raha hai, 1638 = dusra version laga hai)"
if ($p.ExitCode -ne 0 -and (Test-Path $log)) {
    Write-Host "---- log me error wali lines ----"
    Select-String -Path $log -Pattern "Return value 3|Error \d+|Note: 1: \d+|CustomAction .* returned actual error" | Select-Object -First 20 | ForEach-Object { $_.Line }
    Write-Host "---------------------------------"
}

$installed = @("$env:ProgramFiles\NPJAVA\NPJAVA.exe", "$env:LOCALAPPDATA\NPJAVA\NPJAVA.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
if ($installed -and $p.ExitCode -eq 0) {
    Write-Host "Installed: $installed   (last write: $((Get-Item $installed).LastWriteTime))"
    Start-Process $installed
} else {
    Write-Warning "MSI install nahi hua (exit code $($p.ExitCode); log: $log). Portable app chala raha hoon (install nahi chahiye)."
    Start-Portable
}
}   # end of: if ($NoInstall) ... else ...

# ---- safai: build ka kachra
try { & "$dir\gradlew.bat" --stop | Out-Null } catch { }
Set-Location $env:USERPROFILE
foreach ($pth in "build","dist",".gradle","core\build","ui\build") { $t = Join-Path $dir $pth; if (Test-Path $t) { Remove-Item $t -Recurse -Force -ErrorAction SilentlyContinue } }
Get-ChildItem $env:TEMP -Directory -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^(jpackage|npjava|jna|pty4j)' } | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
Get-ChildItem (Join-Path $env:USERPROFILE ".gradle\daemon") -Recurse -Filter "*.log" -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -lt (Get-Date).AddDays(-1) } | Remove-Item -Force -ErrorAction SilentlyContinue
if ($exit -eq 0 -and (Test-Path $log)) { Remove-Item $log -Force -ErrorAction SilentlyContinue }
Get-ChildItem $down -Filter "NPJAVA-Windows*.zip" -ErrorAction SilentlyContinue | Remove-Item -Force
Write-Host "Done. Source folder: $dir"
