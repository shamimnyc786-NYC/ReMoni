$principal = New-Object Security.Principal.WindowsPrincipal([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    $hostExe = try { (Get-Process -Id $PID).Path } catch { "powershell.exe" }
    $argList = "-NoProfile -ExecutionPolicy Bypass -File `"$PSCommandPath`""
    Start-Process -FilePath $hostExe -ArgumentList $argList -Verb RunAs
    exit 0
}

$cert = Get-ChildItem Cert:\CurrentUser\My -CodeSigningCert | Select-Object -First 1
if ($cert) {
    Set-AuthenticodeSignature -FilePath 'C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor\KonnectedMeshWatchdogAdmin.ps1' -Certificate $cert | Out-Null
    Set-AuthenticodeSignature -FilePath 'C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor\Invoke-HermesAdbSupervisor.ps1' -Certificate $cert | Out-Null
    Write-Host "Signed scripts successfully with cert thumbprint: $($cert.Thumbprint)" -ForegroundColor Green
} else {
    Write-Warning "Code signing cert not found."
}

$pwshCmd = Get-Command "pwsh.exe" -ErrorAction SilentlyContinue
$shellExe = if ($pwshCmd) { $pwshCmd.Source } else { "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe" }

$taskName = "HermesStreamHealthAudit"
$scriptPath = "C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor\Invoke-HermesAdbSupervisor.ps1"
$workDir = "C:\Users\Shamim\AndroidStudioProjects\RemoteMonitor"
$taskArgs = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$scriptPath`" -Action StreamAudit"

$action = New-ScheduledTaskAction -Execute $shellExe -Argument $taskArgs -WorkingDirectory $workDir
$trigger = New-ScheduledTaskTrigger -Once -At (Get-Date) -RepetitionInterval (New-TimeSpan -Minutes 5)
$currentId = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$taskPrin = New-ScheduledTaskPrincipal -UserId $currentId -LogonType Interactive -RunLevel Highest
$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -MultipleInstances IgnoreNew

Register-ScheduledTask `
    -TaskName $taskName `
    -Action $action `
    -Trigger $trigger `
    -Principal $taskPrin `
    -Settings $settings `
    -Description "Hermes Stream & Tailscale Route Health Audit (Every 5m, Highest Privileges)" `
    -Force | Out-Null

Start-ScheduledTask -TaskName $taskName
Write-Host "Registered and triggered Scheduled Task: HermesStreamHealthAudit" -ForegroundColor Green
