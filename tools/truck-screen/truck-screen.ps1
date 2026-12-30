# Shows Android Auto from the phone in a window the size of the truck's Sync 3 screen.
# Downloads Google's adb and Desktop Head Unit once, into %LOCALAPPDATA%\TruckScreen.
# It installs nothing on the phone.
#
#   -SetupOnly  download the tools and stop
#   -Pair       pair the phone over Wi-Fi first (no cable or USB driver needed)
#   -Cluster    also open a gauge cluster window (uses Google's 2.1 beta head unit)
param([switch]$SetupOnly, [switch]$Pair, [switch]$Cluster)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # Windows PowerShell downloads crawl with the bar on
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$base = 'https://dl.google.com/android/repository'
$root = Join-Path $env:LOCALAPPDATA 'TruckScreen'

# Checksums are the ones in Google's repository2-3.xml.
function Get-Tool([string]$Name, [string]$Zip, [string]$Sha1) {
    $dir = Join-Path $root $Name
    if (Test-Path $dir) { return $dir }
    New-Item -ItemType Directory -Force $root | Out-Null
    $file = Join-Path $root $Zip
    Write-Host "Downloading $Zip ..."
    Invoke-WebRequest "$base/$Zip" -OutFile $file -UseBasicParsing
    if ((Get-FileHash $file -Algorithm SHA1).Hash -ne $Sha1) {
        Remove-Item $file
        throw "$Zip did not match Google's checksum. Try again."
    }
    # Unpacked beside its final name first, so a broken unpack is never taken for a finished one.
    $part = "$dir.part"
    if (Test-Path $part) { Remove-Item -Recurse -Force $part }
    Expand-Archive $file $part
    Move-Item $part $dir
    Remove-Item $file
    return $dir
}

$adbDir = Get-Tool 'platform-tools-37.0.3' 'platform-tools_r37.0.3-win.zip' '7fea85bc18d0480bc81d3603952d666f49496e5a'
if ($Cluster) {
    $dhuDir = Get-Tool 'head-unit-2.1' 'desktop-head-unit-windows-x64_r02.1.zip' 'c27bf84e59dda7b79315b6ca2a314063feffd6ac'
} else {
    $dhuDir = Get-Tool 'head-unit-2.0' 'desktop-head-unit-windows-x64_r02.0.zip' '680418d5aca256cce151eb7f9527294e95b6bb8a'
}
$adb = Join-Path $adbDir 'platform-tools\adb.exe'
$dhu = Join-Path $dhuDir 'desktop-head-unit.exe'
Write-Host "Tools ready in $root"
if ($SetupOnly) { return }

if ($Pair) {
    Write-Host 'Phone: Settings > System > Developer options > Wireless debugging > Pair device with pairing code.'
    $address = Read-Host 'IP address and port shown in the pairing box'
    & $adb pair $address
    if ($LASTEXITCODE -ne 0) { throw 'Pairing failed.' }
    $address = Read-Host 'IP address and port on the main Wireless debugging page (a different port)'
    & $adb connect $address
}

$lines = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S' })
if ($lines -match '\sunauthorized') { throw 'Unlock the phone and allow USB debugging, then run this again.' }
$ready = @($lines | Where-Object { $_ -match '\sdevice$' } | ForEach-Object { ($_ -split '\s+')[0] })
if ($ready.Count -eq 0) {
    throw 'No phone found. Plug it in with USB debugging on, or run: truck-screen.cmd -Pair'
}
$phone = $ready[0]

& $adb -s $phone forward tcp:5277 tcp:5277 | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Could not open the connection to the phone.' }

Write-Host ''
Write-Host 'Phone: Android Auto settings > three-dot menu > Start head unit server. Keep it unlocked.'
Write-Host 'Type here while it runs:  fuel 28   night   day   screenshot name.png   quit'
Write-Host ''
$configs = @('-c', (Join-Path $PSScriptRoot 'sync3.ini'))
if ($Cluster) { $configs += @('-c', (Join-Path $dhuDir 'config\cluster.ini')) }
& $dhu @configs
