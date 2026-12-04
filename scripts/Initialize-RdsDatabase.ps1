# One-time RDS setup: creates mac_dev and mac_prod, their tables and least-privilege app accounts.
# Run it yourself with the SSM port forward open. mysql.exe prompts for the master password; it is never stored.
# Generated app passwords go only to secrets/rds-app-accounts.env (git-ignored).
param(
    [string]$HostName = '127.0.0.1',
    [int]$Port = 3307,
    [Parameter(Mandatory = $true)][string]$MasterUser,
    [string]$MySql = "$env:LOCALAPPDATA\Programs\mysql-8.0.33-winx64\bin\mysql.exe"
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$secretDir = Join-Path $root 'secrets'
$secretFile = Join-Path $secretDir 'rds-app-accounts.env'
$sqlFile = Join-Path $secretDir 'rds-init.tmp.sql'
if (-not (Test-Path $MySql)) { throw "mysql.exe not found: $MySql" }
if (Test-Path $secretFile) { throw "$secretFile already exists. Setup may have run before; check RDS first." }
New-Item -ItemType Directory -Force $secretDir | Out-Null

function New-AppPassword {
    $bytes = New-Object byte[] 32
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([BitConverter]::ToString($bytes) -replace '-', '').ToLower()
}

$utf8 = New-Object System.Text.UTF8Encoding($false)
$schema = [IO.File]::ReadAllText((Join-Path $root 'sql\09_rds_schema_create.sql'), $utf8)
$sql = ''
$secrets = ''
foreach ($name in 'mac_dev', 'mac_prod') {
    $password = New-AppPassword
    $grantName = $name.Replace('_', '\_')
    # No IF NOT EXISTS: an existing database or account stops the script instead of being changed.
    $sql += "CREATE DATABASE ``$name`` CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;`nUSE ``$name``;`n$schema`n"
    $sql += "CREATE USER '${name}_app'@'%' IDENTIFIED BY '$password' REQUIRE SSL;`n"
    $sql += "GRANT SELECT, INSERT, UPDATE, DELETE ON ``$grantName``.* TO '${name}_app'@'%';`n"
    $secrets += "# $name`nDB_USERNAME=${name}_app`nDB_PASSWORD=$password`n`n"
}
$sql += "SELECT table_schema, COUNT(*) AS tables_created FROM information_schema.tables WHERE table_schema IN ('mac_dev', 'mac_prod') GROUP BY table_schema;`n"

try {
    [IO.File]::WriteAllText($secretFile, $secrets, $utf8)
    [IO.File]::WriteAllText($sqlFile, $sql, $utf8)
    & $MySql "--host=$HostName" "--port=$Port" "--user=$MasterUser" --password --ssl-mode=REQUIRED --default-character-set=utf8mb4 -e "source $($sqlFile.Replace('\', '/'))"
    if ($LASTEXITCODE -ne 0) { throw "mysql failed ($LASTEXITCODE). Some objects may exist. Check RDS before deleting $secretFile and retrying." }
    Write-Host "Done. App passwords: $secretFile"
} finally {
    if (Test-Path $sqlFile) { Remove-Item $sqlFile -Force }
}
