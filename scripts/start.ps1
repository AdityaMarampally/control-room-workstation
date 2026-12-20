$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$jdk = Get-ChildItem -Directory -Filter 'jdk21*' | Select-Object -First 1
$java = if ($jdk) {Join-Path $jdk.FullName 'bin\java.exe'} else {'java'}
if (!(Test-Path target\controlroom-1.0.0.jar)) {throw 'Run mvn verify with Java 21 before starting.'}
& $java -jar target\controlroom-1.0.0.jar
