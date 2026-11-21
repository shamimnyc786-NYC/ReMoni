#Requires -Version 5.1
<#
.SYNOPSIS
    Installs the RemoteMonitor widget auto-startup shortcut and the 1-click
    "Restart & Debug RemoteMonitor" desktop icon.

.DESCRIPTION
    Run once from an elevated-or-normal PowerShell (normal is enough):
        powershell -ExecutionPolicy Bypass -File Install-Widget-Shortcuts.ps1

    Creates:
      1. %APPDATA%\...\Startup\RemoteMonitor_VirtualADB_Widget.lnk
         -> wscript.exe "C:\Scripts\Launch-VirtualAdbWidget.vbs"
      2. Desktop\Restart & Debug RemoteMonitor.lnk
         -> powershell.exe -ExecutionPolicy Bypass -File
            "C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1"
#>

[CmdletBinding()]
param(
    [string]$ScriptsDir = 'C:\Scripts'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function New-Shortcut($linkPath, $target, $arguments, $iconLocation, $description) {
    $shell = New-Object -ComObject WScript.Shell
    try {
        $lnk = $shell.CreateShortcut($linkPath)
        $lnk.TargetPath = $target
        $lnk.Arguments = $arguments
        $lnk.WorkingDirectory = $ScriptsDir
        $lnk.IconLocation = $iconLocation
        $lnk.Description = $description
        $lnk.WindowStyle = 7 # minimized (debug console) / hidden-ish for wscript
        $lnk.Save()
    } finally {
        [System.Runtime.Interopservices.Marshal]::ReleaseComObject($shell) | Out-Null
    }
    Write-Host "Created: $linkPath" -ForegroundColor Green
}

$startupLink = Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\Startup\RemoteMonitor_VirtualADB_Widget.lnk'
New-Shortcut $startupLink `
    -target "$env:SystemRoot\System32\wscript.exe" `
    -arguments "`"$ScriptsDir\Launch-VirtualAdbWidget.vbs`"" `
    -iconLocation "$env:SystemRoot\System32\shell32.dll,25" `
    -description 'Auto-start RemoteMonitor Virtual ADB desktop widget'

$desktopLink = Join-Path ([Environment]::GetFolderPath('Desktop')) 'Restart & Debug RemoteMonitor.lnk'
New-Shortcut $desktopLink `
    -target "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" `
    -arguments "-NoProfile -ExecutionPolicy Bypass -File `"$ScriptsDir\Restart-And-Debug-RemoteMonitor.ps1`"" `
    -iconLocation "$env:SystemRoot\System32\shell32.dll,13" `
    -description '1-click rebuild, install, launch, and crash-check RemoteMonitor on emulator-5554'

Write-Host 'Done. Log off/on (or double-click the Startup shortcut) to start the widget.' -ForegroundColor Cyan
