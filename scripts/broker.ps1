$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$jdk = Get-ChildItem -Directory -Filter 'jdk21*' | Select-Object -First 1
$java = if ($jdk) {Join-Path $jdk.FullName 'bin\java.exe'} else {'java'}
$report = 'target\surefire-reports\TEST-lab.KafkaTest.xml'
if (!(Test-Path $report)) {throw 'Run mvn verify with Java 21 first.'}
[xml]$xml = Get-Content -Raw -Encoding UTF8 $report
$cp = ($xml.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
if (!$cp) {throw 'Test class path missing. Re-run mvn verify.'}
$arg = '-cp "' + $cp.Replace('\','/') + '" lab.LocalBroker'
[IO.File]::WriteAllText("$pwd\target\broker.args",$arg,[Text.UTF8Encoding]::new($false))
& $java '@target/broker.args'
