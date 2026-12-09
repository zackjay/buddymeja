@echo off
rem Hentikan Jarvis Hub (dan sesi Claude Code yang dimulakannya).
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='node.exe'\" | Where-Object { $_.CommandLine -like '*jarvis-hub.js*' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }"
echo Jarvis Hub dihentikan.
