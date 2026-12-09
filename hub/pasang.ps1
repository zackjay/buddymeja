# Pemasang Jarvis Hub untuk Windows (PC devpx).
# Guna (PowerShell):
#   powershell -ExecutionPolicy Bypass -File pasang.ps1 -Reg <kunci-pendaftaran> [-Root C:\ProjectX]
# Atau terus dari GitHub:
#   iwr https://raw.githubusercontent.com/zackjay/buddymeja/main/hub/pasang.ps1 -OutFile $env:TEMP\pasang.ps1; powershell -ExecutionPolicy Bypass -File $env:TEMP\pasang.ps1 -Reg <kunci>
param(
  [string]$Reg = "",
  [string]$Root = "C:\ProjectX",
  [string]$Relay = "https://jarvis.msims.tech/r/api.php",
  [string]$BrainModel = "sonnet",
  [int]$PairTtl = 1800,
  [switch]$NoLogin,
  [switch]$NoPair
)
$ErrorActionPreference = "Stop"
$dst = Join-Path $env:USERPROFILE "JarvisHub"
$cfgDir = Join-Path $env:USERPROFILE ".jarvis-hub"

function Refresh-Path {
  $env:Path = [Environment]::GetEnvironmentVariable("Path", "Machine") + ";" + [Environment]::GetEnvironmentVariable("Path", "User")
}

Write-Host "== Jarvis Hub: pemasangan ==" -ForegroundColor Cyan

# 1. Node.js
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
if (-not $node) {
  Write-Host "Memasang Node.js LTS melalui winget..."
  winget install -e --id OpenJS.NodeJS.LTS --accept-source-agreements --accept-package-agreements --silent
  Refresh-Path
  $node = (Get-Command node -ErrorAction SilentlyContinue).Source
  if (-not $node) { throw "Node.js gagal dipasang. Pasang dari https://nodejs.org kemudian cuba lagi." }
}
Write-Host "Node.js: $(& $node -v)  ($node)"

# 2. Claude Code
$claude = (Get-Command claude -ErrorAction SilentlyContinue).Source
if (-not $claude -and (Test-Path "$env:USERPROFILE\.local\bin\claude.exe")) { $claude = "$env:USERPROFILE\.local\bin\claude.exe" }
if (-not $claude) {
  Write-Host "Memasang Claude Code (pemasang rasmi)..."
  Invoke-RestMethod https://claude.ai/install.ps1 | Invoke-Expression
  Refresh-Path
  $claude = (Get-Command claude -ErrorAction SilentlyContinue).Source
  if (-not $claude -and (Test-Path "$env:USERPROFILE\.local\bin\claude.exe")) { $claude = "$env:USERPROFILE\.local\bin\claude.exe" }
  if (-not $claude) { throw "Claude Code gagal dipasang." }
}
Write-Host "Claude Code: $(& $claude --version)  ($claude)"
$binDir = Split-Path $claude -Parent
$userPath = [Environment]::GetEnvironmentVariable("Path", "User")
if ($userPath -notlike "*$binDir*") {
  [Environment]::SetEnvironmentVariable("Path", ($userPath.TrimEnd(';') + ";" + $binDir), "User")
  Refresh-Path
  Write-Host "Ditambah ke PATH pengguna: $binDir"
}
Write-Host "Mengemas kini Claude Code..."
try { & $claude update 2>&1 | Out-Host } catch { Write-Host "Kemas kini dilangkau: $_" }

# 3. Muat turun fail hub terkini
Write-Host "Memuat turun Jarvis Hub..."
$zip = Join-Path $env:TEMP "buddymeja-main.zip"
$tmp = Join-Path $env:TEMP "buddymeja-main-x"
Invoke-WebRequest "https://github.com/zackjay/buddymeja/archive/refs/heads/main.zip" -OutFile $zip -UseBasicParsing
if (Test-Path $tmp) { Remove-Item $tmp -Recurse -Force }
Expand-Archive $zip $tmp -Force
if (Test-Path "$dst\henti-hub.cmd") { & "$dst\henti-hub.cmd" | Out-Null; Start-Sleep -Seconds 1 }
New-Item -ItemType Directory -Force $dst | Out-Null
Copy-Item (Join-Path $tmp "buddymeja-main\hub\*") $dst -Recurse -Force
Write-Host "Fail hub di $dst"

# 4. Pelancar tersembunyi + mula automatik semasa log masuk
$launcher = Join-Path $dst "mula-hub.cmd"
Set-Content $launcher -Encoding ASCII -Value @"
@echo off
cd /d "%~dp0"
"$node" "%~dp0jarvis-hub.js" >> "%USERPROFILE%\.jarvis-hub\hub.out" 2>&1
"@
$vbsText = 'CreateObject("WScript.Shell").Run """' + $launcher + '""", 0, False'
$startup = [Environment]::GetFolderPath("Startup")
Set-Content (Join-Path $startup "JarvisHub.vbs") -Encoding ASCII -Value $vbsText
Set-Content (Join-Path $dst "mula-tersembunyi.vbs") -Encoding ASCII -Value $vbsText
Write-Host "Mula automatik dipasang: $startup\JarvisHub.vbs"

# 5. Setup sekali (daftar dengan relay + kod padanan)
New-Item -ItemType Directory -Force $cfgDir | Out-Null
if (-not (Test-Path (Join-Path $cfgDir "config.json"))) {
  if (-not $Reg) { throw "Kali pertama: perlu -Reg <kunci-pendaftaran>." }
  & $node (Join-Path $dst "jarvis-hub.js") setup --relay $Relay --reg $Reg --root $Root --brain-model $BrainModel --ttl $PairTtl
} else {
  Write-Host "Konfigurasi sedia ada dikekalkan ($cfgDir\config.json)."
  if (-not $NoPair) { & $node (Join-Path $dst "jarvis-hub.js") pair --ttl $PairTtl }
}

# 6. Mulakan sekarang
Start-Process wscript.exe -ArgumentList "`"$(Join-Path $dst 'mula-tersembunyi.vbs')`""
Start-Sleep -Seconds 3

# 7. Log masuk Claude Code (langganan Claude) jika belum
function Test-ClaudeLogin { ((& $claude auth status 2>$null) | Out-String) -match '"loggedIn":\s*true' }
if ($NoLogin) {
  Write-Host "Log masuk dilangkau (-NoLogin). Status: $((& $claude auth status 2>$null) | Out-String)"
} elseif (-not (Test-ClaudeLogin)) {
  Write-Host "Claude Code belum log masuk. Membuka pelayar untuk log masuk akaun Claude..." -ForegroundColor Yellow
  $login = Start-Process $claude -ArgumentList "auth", "login", "--claudeai" -PassThru
  $deadline = (Get-Date).AddMinutes(15)
  while (-not (Test-ClaudeLogin) -and (Get-Date) -lt $deadline) { Start-Sleep -Seconds 5 }
  if (Test-ClaudeLogin) {
    Write-Host "Claude Code sudah log masuk." -ForegroundColor Green
    & "$dst\henti-hub.cmd" | Out-Null
    Start-Sleep -Seconds 2
    Start-Process wscript.exe -ArgumentList "`"$(Join-Path $dst 'mula-tersembunyi.vbs')`""
    Start-Sleep -Seconds 3
  } else {
    Write-Host "Log masuk belum selesai. Jalankan: claude auth login" -ForegroundColor Yellow
  }
} else {
  Write-Host "Claude Code sudah log masuk."
}
try {
  $h = Invoke-RestMethod "http://127.0.0.1:47821/health" -TimeoutSec 5
  Write-Host "Jarvis Hub BERJALAN (v$($h.v))." -ForegroundColor Green
} catch {
  Write-Host "Hub belum menjawab; semak $cfgDir\hub.log" -ForegroundColor Yellow
}
Write-Host "--- Aplikasi yang dijumpai ---"
& $node (Join-Path $dst "jarvis-hub.js") apps
Write-Host "Log: $cfgDir\hub.log"
