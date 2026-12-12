param(
    [string]$BinaryPath = "C:\Program Files\AuraServer\aura-core.exe",
    [string]$DataDir = "$env:ProgramData\AuraServer",
    [string]$BindAddr = "0.0.0.0:8443"
)

$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force -Path $DataDir | Out-Null

$ServiceName = "AuraServer"
$Existing = Get-Service -Name $ServiceName -ErrorAction SilentlyContinue
if ($Existing) {
    Stop-Service -Name $ServiceName -Force -ErrorAction SilentlyContinue
    sc.exe delete $ServiceName | Out-Null
    Start-Sleep -Seconds 2
}

[System.Environment]::SetEnvironmentVariable("AURA_DATA_DIR", $DataDir, "Machine")
[System.Environment]::SetEnvironmentVariable("AURA_BIND_ADDR", $BindAddr, "Machine")

sc.exe create $ServiceName binPath= "`"$BinaryPath`"" start= auto DisplayName= "AuraServer Local-First Hub" | Out-Null
sc.exe description $ServiceName "Local-first AuraServer media, AuraConnect, SmartHub, and Jarvis daemon" | Out-Null

if (-not (Get-NetFirewallRule -DisplayName "AuraServer HTTPS" -ErrorAction SilentlyContinue)) {
    New-NetFirewallRule -DisplayName "AuraServer HTTPS" -Direction Inbound -Protocol TCP -LocalPort 8443 -Action Allow | Out-Null
}

Start-Service -Name $ServiceName
Write-Host "AuraServer Windows service installed and started on $BindAddr (DataDir: $DataDir)."
