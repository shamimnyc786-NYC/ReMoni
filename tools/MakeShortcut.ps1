$desktop = [Environment]::GetFolderPath("Desktop")
$linkPath = Join-Path $desktop "Konnected Mesh Watchdog Admin.lnk"
$WshShell = New-Object -ComObject WScript.Shell
$Shortcut = $WshShell.CreateShortcut($linkPath)
$Shortcut.TargetPath = "pwsh.exe"
$Shortcut.Arguments = "-NoProfile -ExecutionPolicy Bypass -File `"C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor\KonnectedMeshWatchdogAdmin.ps1`""
$Shortcut.WorkingDirectory = "C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor"
$Shortcut.Description = "Konnected Mesh Watchdog & Admin Dashboard"
$Shortcut.Save()
Write-Host "Created desktop shortcut at: $linkPath" -ForegroundColor Green
