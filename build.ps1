# Builds, signs and (optionally) installs VPN Key on the Shield.
#   .\build.ps1            build + sign
#   .\build.ps1 -Install   build + sign + adb install
param([switch]$Install, [string]$Device = "")
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$here = $PSScriptRoot
if ($env:JAVA_HOME) { $env:Path = "$env:JAVA_HOME\bin;" + $env:Path }
Set-Location $here

Remove-Item -Recurse -Force cls, out, proj\build, unsigned.apk -ErrorAction SilentlyContinue
New-Item -ItemType Directory cls | Out-Null

$srcs = Get-ChildItem -Recurse src -Filter *.java | % FullName
javac --release 11 -nowarn -cp "$root\sdk\android33.jar" -d cls @srcs
if ($LASTEXITCODE) { throw "javac failed" }

Remove-Item proj\classes.dex -ErrorAction SilentlyContinue
$classes = Get-ChildItem -Recurse cls -Filter *.class | % FullName
java -cp "$root\sdk\d8.jar" com.android.tools.r8.D8 --release --min-api 30 --lib "$root\sdk\android33.jar" --output proj @classes
if ($LASTEXITCODE -or -not (Test-Path proj\classes.dex)) { throw "d8 failed" }

java -jar "$root\tools\apktool.jar" b proj -o unsigned.apk 2>&1 | Select-String -Pattern "Built|rror|Exception"
if (-not (Test-Path unsigned.apk)) { throw "apktool failed" }

# Sign with the local platform key. The key file is not part of this repository.
throw "Unsigned APK is ready. Sign it with the local platform key, which is not included here."
$apk = Get-ChildItem out -Filter *.apk | Select-Object -First 1
if (-not $apk) { throw "signing failed" }
$ver = (Select-String -Path proj\apktool.yml -Pattern "versionName: (.*)").Matches[0].Groups[1].Value
$final = "$root\VpnKey_$ver.apk"
Copy-Item $apk.FullName $final -Force
Write-Host "APK: $final"

if ($Install) {
    adb -s $Device install -r -g $final
}
