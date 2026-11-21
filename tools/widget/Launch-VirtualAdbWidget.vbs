' Runs Start-VirtualAdbWidget.ps1 completely hidden (no flashing console).
' Deploy target: C:\Scripts\Launch-VirtualAdbWidget.vbs
Option Explicit

Dim shell, scriptPath
Set shell = CreateObject("WScript.Shell")
scriptPath = CreateObject("Scripting.FileSystemObject") _
    .GetParentFolderName(WScript.ScriptFullName) & "\Start-VirtualAdbWidget.ps1"
shell.Run "powershell.exe -NoProfile -ExecutionPolicy Bypass -File """ & scriptPath & """", 0, False
Set shell = Nothing
