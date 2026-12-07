param([Parameter(Mandatory=$true)][string]$InstallDirectory)
$ErrorActionPreference = 'Stop'
# Ask Core to flush its state and stop normally before replacing its files.
try {
    Invoke-RestMethod -Uri 'http://127.0.0.1:8989/api/v1/admin/server/quit' -Method Post -ContentType 'application/json' -Body '{}' -TimeoutSec 3 | Out-Null
} catch { }
$target = [IO.Path]::GetFullPath((Join-Path $InstallDirectory 'AuraCore.exe'))
for ($attempt = 0; $attempt -lt 40; $attempt++) {
    $running = @(Get-CimInstance Win32_Process -Filter "Name = 'AuraCore.exe'" | Where-Object {
        $_.ExecutablePath -and [string]::Equals($_.ExecutablePath, $target, [StringComparison]::OrdinalIgnoreCase)
    })
    if ($running.Count -eq 0) { exit 0 }
    Start-Sleep -Milliseconds 500
}
# Do not force-kill a server or risk an interrupted database write.
Write-Error 'AuraCore is still running. Close AuraCore and retry the update.'
exit 1
