#Requires -RunAsAdministrator
<#
.SYNOPSIS
  Installs (or removes) the Pocket Wake agent as a Windows service.

.DESCRIPTION
  Copies pocketwake-agent.exe to "C:\Program Files\PocketWake", keeps its config in
  "C:\ProgramData\PocketWake\agent.json" (readable only by SYSTEM and Administrators, since it
  holds the agent's broker password), and registers the "PocketWakeAgent" service: automatic
  start, restarted if it stops unexpectedly, running as LocalSystem (needed to sleep or shut
  down the PC and to start and stop the remote-desktop service).

  The first run writes an example config and stops so you can fill it in; run it again
  afterwards.

.EXAMPLE
  .\install-windows.ps1 -Exe .\pocketwake-agent.exe
.EXAMPLE
  .\install-windows.ps1 -Uninstall
#>
param(
    [string]$Exe = (Join-Path $PSScriptRoot 'pocketwake-agent.exe'),
    [switch]$Uninstall,
    [switch]$RemoveConfig
)
$ErrorActionPreference = 'Stop'
$Service = 'PocketWakeAgent'
$ProgramDir = Join-Path $env:ProgramFiles 'PocketWake'
$ConfigDir = Join-Path $env:ProgramData 'PocketWake'
$Config = Join-Path $ConfigDir 'agent.json'
$Target = Join-Path $ProgramDir 'pocketwake-agent.exe'

function Remove-AgentService {
    if (Get-Service $Service -ErrorAction SilentlyContinue) {
        Stop-Service $Service -Force -ErrorAction SilentlyContinue
        & sc.exe delete $Service | Out-Null
        Write-Host "Removed the $Service service"
    }
}

if ($Uninstall) {
    Remove-AgentService
    if (Test-Path $ProgramDir) { Remove-Item $ProgramDir -Recurse -Force }
    if ($RemoveConfig -and (Test-Path $ConfigDir)) { Remove-Item $ConfigDir -Recurse -Force; Write-Host "Removed $ConfigDir" }
    elseif (Test-Path $Config) { Write-Host "Kept $Config (add -RemoveConfig to delete it)" }
    return
}

if (-not (Test-Path $Exe)) { throw "Can't find $Exe. Build it with: dotnet publish src/PocketWake.Agent -c Release -r win-x64 -o publish/win-x64" }

# Config folder: SYSTEM and Administrators only.
New-Item -ItemType Directory -Force $ConfigDir | Out-Null
& icacls.exe $ConfigDir /inheritance:r /grant:r '*S-1-5-18:(OI)(CI)F' '*S-1-5-32-544:(OI)(CI)F' | Out-Null

if (-not (Test-Path $Config)) {
    & $Exe --example | Set-Content -Encoding utf8 $Config
    Write-Host "Wrote an example config to $Config"
    Write-Host "Fill in the PC's name (as on the board), the broker address and this agent's own login, then run this script again."
    return
}

& $Exe --check --config $Config
if ($LASTEXITCODE -ne 0) { throw "Fix $Config and run this script again." }

Remove-AgentService
New-Item -ItemType Directory -Force $ProgramDir | Out-Null
Copy-Item $Exe $Target -Force

New-Service -Name $Service -BinaryPathName "`"$Target`"" -DisplayName 'Pocket Wake agent' `
    -Description 'Sleeps or shuts down this PC and starts its remote-desktop service when asked from the Pocket Wake app.' `
    -StartupType Automatic | Out-Null
# Restart after 10 s if it stops unexpectedly (twice), then after a minute.
& sc.exe failure $Service reset= 86400 actions= restart/10000/restart/10000/restart/60000 | Out-Null
Start-Service $Service
Write-Host "Installed and started $Service. Logs: Event Viewer > Windows Logs > Application, source $Service."
Write-Host "On start the service encrypts the broker password in $Config (DPAPI, for LocalSystem on this PC only)."
