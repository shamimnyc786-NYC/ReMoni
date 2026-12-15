
Set-StrictMode -Version Latest
$desktop = [Environment]::GetFolderPath("Desktop")
$linkPath = Join-Path $desktop "Konnected Mesh Watchdog Admin.lnk"
$WshShell = New-Object -ComObject WScript.Shell
$Shortcut = $WshShell.CreateShortcut($linkPath)
$Shortcut.TargetPath = "pwsh.exe"
$Shortcut.Arguments = "-NoProfile -ExecutionPolicy Bypass -File `"E:\Workspaces\ReMoni\KonnectedMeshWatchdogAdmin.ps1`""
$Shortcut.WorkingDirectory = "E:\Workspaces\ReMoni"
$Shortcut.Description = "Konnected Mesh Watchdog & Admin Dashboard"
$Shortcut.Save()
Write-Host "Created desktop shortcut at: $linkPath" -ForegroundColor Green
