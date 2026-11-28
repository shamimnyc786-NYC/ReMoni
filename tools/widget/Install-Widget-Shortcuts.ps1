#Requires -Version 7.0
<#
.SYNOPSIS
    Installs the RemoteMonitor widget auto-startup shortcut and the 1-click
    "Restart & Debug RemoteMonitor" desktop icon using PowerShell 7 (zero WSH/.vbs).

.DESCRIPTION
    Run once from PowerShell 7:
        pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1
        pwsh -NoProfile -ExecutionPolicy Bypass -File tools\widget\Install-Widget-Shortcuts.ps1 -WhatIf

    Creates (via native Shell32 IShellLinkW COM interop — no WScript.Shell / WSH):
      1. %APPDATA%\...\Startup\RemoteMonitor_VirtualADB_Widget.lnk
         -> pwsh.exe -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File
            "C:\Scripts\Start-VirtualAdbWidget.ps1"
      2. Desktop\Restart & Debug RemoteMonitor.lnk
         -> pwsh.exe -NoProfile -ExecutionPolicy Bypass -File
            "C:\Scripts\Restart-And-Debug-RemoteMonitor.ps1"
#>

[CmdletBinding(SupportsShouldProcess)]
param(
    [string]$ScriptsDir = 'C:\Scripts'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Resolve-PwshPath {
    $cmd = Get-Command pwsh.exe -ErrorAction SilentlyContinue
    if ($null -ne $cmd -and -not [string]::IsNullOrWhiteSpace($cmd.Source)) {
        return $cmd.Source
    }
    $candidates = @(
        (Join-Path $PSHOME 'pwsh.exe'),
        'C:\Program Files\PowerShell\7\pwsh.exe',
        (Join-Path $env:LOCALAPPDATA 'Microsoft\WindowsApps\pwsh.exe')
    )
    foreach ($candidate in $candidates) {
        if (-not [string]::IsNullOrWhiteSpace($candidate) -and (Test-Path -LiteralPath $candidate)) {
            return $candidate
        }
    }
    throw 'pwsh.exe (PowerShell 7+) not found. Install PowerShell 7+ before creating shortcuts.'
}

$shellLinkSource = @'
using System;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using System.Text;

public static class NativeShortcutCreator {
    [ComImport]
    [Guid("00021401-0000-0000-C000-000000000046")]
    private class ShellLink { }

    [ComImport]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    [Guid("000214F9-0000-0000-C000-000000000046")]
    private interface IShellLinkW {
        void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszFile, int cchMaxPath, IntPtr pfd, uint fFlags);
        void GetIDList(out IntPtr ppidl);
        void SetIDList(IntPtr pidl);
        void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszName, int cchMaxName);
        void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string pszName);
        void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszDir, int cchMaxPath);
        void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string pszDir);
        void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszArgs, int cchMaxPath);
        void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string pszArgs);
        void GetHotkey(out short pwHotkey);
        void SetHotkey(short wHotkey);
        void GetShowCmd(out int piShowCmd);
        void SetShowCmd(int iShowCmd);
        void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pszIconPath, int cchIconPath, out int piIcon);
        void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string pszIconPath, int iIcon);
        void SetRelativePath([MarshalAs(UnmanagedType.LPWStr)] string pszPathRel, uint dwReserved);
        void Resolve(IntPtr hwnd, uint fFlags);
        void SetPath([MarshalAs(UnmanagedType.LPWStr)] string pszFile);
    }

    public static void SaveShortcut(
        string linkPath,
        string targetPath,
        string arguments,
        string workingDirectory,
        string iconPath,
        int iconIndex,
        string description,
        int showCmd)
    {
        IShellLinkW link = (IShellLinkW)new ShellLink();
        try {
            link.SetPath(targetPath);
            link.SetArguments(arguments ?? string.Empty);
            if (!string.IsNullOrWhiteSpace(workingDirectory)) {
                link.SetWorkingDirectory(workingDirectory);
            }
            if (!string.IsNullOrWhiteSpace(iconPath)) {
                link.SetIconLocation(iconPath, iconIndex);
            }
            if (!string.IsNullOrWhiteSpace(description)) {
                link.SetDescription(description);
            }
            link.SetShowCmd(showCmd);
            IPersistFile file = (IPersistFile)link;
            file.Save(linkPath, false);
        } finally {
            Marshal.FinalReleaseComObject(link);
        }
    }
}
'@

if (-not ([System.Management.Automation.PSTypeName]'NativeShortcutCreator').Type) {
    Add-Type -TypeDefinition $shellLinkSource -Language CSharp | Out-Null
}

function New-NativeShortcut {
    param(
        [Parameter(Mandatory)][string]$LinkPath,
        [Parameter(Mandatory)][string]$Target,
        [Parameter(Mandatory)][string]$Arguments,
        [Parameter(Mandatory)][string]$IconPath,
        [Parameter(Mandatory)][int]$IconIndex,
        [Parameter(Mandatory)][string]$Description,
        [int]$ShowCmd = 7 # SW_SHOWMINNOACTIVE
    )
    if ($PSCmdlet.ShouldProcess($LinkPath, "Create .lnk shortcut targeting $Target $Arguments")) {
        $parent = Split-Path -Path $LinkPath -Parent
        if (-not (Test-Path -LiteralPath $parent)) {
            New-Item -ItemType Directory -Path $parent -Force | Out-Null
        }
        [NativeShortcutCreator]::SaveShortcut(
            $LinkPath,
            $Target,
            $Arguments,
            $ScriptsDir,
            $IconPath,
            $IconIndex,
            $Description,
            $ShowCmd
        )
        Write-Host "Created: $LinkPath" -ForegroundColor Green
    }
}

$pwshPath = Resolve-PwshPath
Write-Host "Using PowerShell 7: $pwshPath" -ForegroundColor DarkGray

$startupLink = Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs\Startup\RemoteMonitor_VirtualADB_Widget.lnk'
New-NativeShortcut `
    -LinkPath $startupLink `
    -Target $pwshPath `
    -Arguments "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$ScriptsDir\Start-VirtualAdbWidget.ps1`"" `
    -IconPath "$env:SystemRoot\System32\shell32.dll" `
    -IconIndex 25 `
    -Description 'Auto-start RemoteMonitor Virtual ADB desktop widget (PowerShell 7, no WSH)' `
    -ShowCmd 7

$desktopLink = Join-Path ([Environment]::GetFolderPath('Desktop')) 'Restart & Debug RemoteMonitor.lnk'
New-NativeShortcut `
    -LinkPath $desktopLink `
    -Target $pwshPath `
    -Arguments "-NoProfile -ExecutionPolicy Bypass -File `"$ScriptsDir\Restart-And-Debug-RemoteMonitor.ps1`"" `
    -IconPath "$env:SystemRoot\System32\shell32.dll" `
    -IconIndex 13 `
    -Description '1-click rebuild, install, launch, and crash-check RemoteMonitor on emulator-5554' `
    -ShowCmd 1

Write-Host 'Done. Log off/on (or double-click the Startup shortcut) to start the widget.' -ForegroundColor Cyan

# SIG # Begin signature block
# MIIFsAYJKoZIhvcNAQcCoIIFoTCCBZ0CAQExDzANBglghkgBZQMEAgEFADB5Bgor
# BgEEAYI3AgEEoGswaTA0BgorBgEEAYI3AgEeMCYCAwEAAAQQH8w7YFlLCE63JNLG
# KX7zUQIBAAIBAAIBAAIBAAIBADAxMA0GCWCGSAFlAwQCAQUABCAESC0pCHXvR5fF
# 5z1wEFUzqNdPoElpwPskgkTTTuPCE6CCAxwwggMYMIICAKADAgECAhAX0RPNTP1X
# iEFMlYaJNqsqMA0GCSqGSIb3DQEBCwUAMCQxIjAgBgNVBAMMGVNoYW1pbSBMb2Nh
# bCBDb2RlIFNpZ25pbmcwHhcNMjYxMTI3MDcyNjA1WhcNMzYxMTI3MDczNjA1WjAk
# MSIwIAYDVQQDDBlTaGFtaW0gTG9jYWwgQ29kZSBTaWduaW5nMIIBIjANBgkqhkiG
# 9w0BAQEFAAOCAQ8AMIIBCgKCAQEAwi8xicwI5sUiFL3P9xT0Il9hbLzmUTDo7dWg
# E13/4F/N4ylFukdpH8+Br12+M8A5vrM3rSVX6BTVjgkhsT3OvtOs5UcxwokxNFOr
# GSP2JMdJVUSqUJ8BjMY9ATXeLpiVHk8uTy22hPgG82STRziEZ2oFhcQWzxE73Y9d
# 4ukwAsgZiIDZwGhyqv5rJthixxRhAveE+6f9effUDQqgDmCWCN5uz1sNxRZSrB9v
# IKoXt+jvGQ54EQP7MXx5t5at/eb0p2UVy33bgQebg3LwpVEJhcIfQi2vCVU7Ie1v
# HOWOAT/WRq0eoIlR2izgqNFHikDwKw8MTfql2vSh11ekwNrQ3QIDAQABo0YwRDAO
# BgNVHQ8BAf8EBAMCB4AwEwYDVR0lBAwwCgYIKwYBBQUHAwMwHQYDVR0OBBYEFNyN
# f9TjtjqCsh/mwYBgvqJPVdzPMA0GCSqGSIb3DQEBCwUAA4IBAQBA7dA6BNFk83Hc
# 96nSYlWYTW+krI8Na0hMOKtRrNZ2XbeoalNkpLIGl1nyJIT2EjnNmHwtI9OBzLnr
# Nmu/O422a2Z5nBk6S7+LGdHuiZHAqusouQKrrhFrLK5uGy5qSVKFLeh2KbnDHZWI
# jkDFEl0+Vbss+r9ecSCgkcHZ/44nBaa3D/MDxlsrKdqCg7JGaAiA+z2HHOpQrdTp
# s68kopii8mWi9dZlc4ucawj9OHmhXDDiOjWNS/KE7w4S6YVt9X1cYzF/YGBJKUJX
# 96UcI9LpjY8sZWkX9YQGBxfFHGX2aHvH9c6/NyAAm910aEUKxPQcZvp55J3wnyWC
# 4scK3qL4MYIB6jCCAeYCAQEwODAkMSIwIAYDVQQDDBlTaGFtaW0gTG9jYWwgQ29k
# ZSBTaWduaW5nAhAX0RPNTP1XiEFMlYaJNqsqMA0GCWCGSAFlAwQCAQUAoIGEMBgG
# CisGAQQBgjcCAQwxCjAIoAKAAKECgAAwGQYJKoZIhvcNAQkDMQwGCisGAQQBgjcC
# AQQwHAYKKwYBBAGCNwIBCzEOMAwGCisGAQQBgjcCARUwLwYJKoZIhvcNAQkEMSIE
# IGFW0zOtOjkf31yoTz13SY+cp/fp/SNRFb81G0nbGq/jMA0GCSqGSIb3DQEBAQUA
# BIIBAFeI0cufc6n+zUPxuGuKXoUtyz/Q2rQT0GSv35sO4pboYbuDKZiyCe7+JLgP
# PoZlHJtaXSCN849iOW/n2SUtbaDeWfGCX8d4UfDARPgA+QwEtwtOSLmsvudct/wm
# bFB0p+rKS+HWRKUgkTRatWNzRjEDQ0ldIWZxf8TY1IXLeYgbgP3bNwWqIOL108lz
# VKbF5kJF/GZHuMGRYSmZ9SXgwvAlYZcps6y0TmdbcXykqs3TspSngoVouNmg3BSB
# nXHV5xNEJ/SLIVJGmzPUjOyf8mXYVjP8gyjbU+NmR0GnboKPgb8VAQeCCIjIJvcM
# EORXDcCztYCD66FdU0kClU5Oa7c=
# SIG # End signature block
