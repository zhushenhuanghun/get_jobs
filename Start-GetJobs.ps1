$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$jdk = Get-ChildItem (Join-Path $PSScriptRoot '.tools/jdk21') -Directory |
    Where-Object { Test-Path (Join-Path $_.FullName 'bin/java.exe') } |
    Select-Object -First 1
if (-not $jdk) { throw 'Local JDK 21 not found under .tools/jdk21.' }

$env:JAVA_HOME = $jdk.FullName
$env:Path = "$env:JAVA_HOME/bin;$env:Path"
$env:HTTP_PROXY = ''
$env:HTTPS_PROXY = ''
$env:ALL_PROXY = ''

& (Join-Path $PSScriptRoot 'start-local.ps1')
exit $LASTEXITCODE
