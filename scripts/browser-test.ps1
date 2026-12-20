Set-Location (Split-Path $PSScriptRoot -Parent)
$env:JAVA_HOME=(Resolve-Path 'jdk21*').Path
$env:CONTROLROOM_KAFKA='true'
$env:KAFKA_BOOTSTRAP_SERVERS='127.0.0.1:19092'
$uniqueTopic='controlroom.lab.'+[guid]::NewGuid().ToString('N')
$testProcess=Start-Process -FilePath "$env:JAVA_HOME\bin\java.exe" -ArgumentList "-jar target/controlroom-1.0.0.jar --server.port=8742 --spring.datasource.url=jdbc:h2:mem:browser --controlroom.topic=$uniqueTopic" -WindowStyle Hidden -RedirectStandardOutput browser.log -RedirectStandardError browser.err.log -PassThru
try{
for($i=0;$i -lt 50;$i++){try{$snapshot=Invoke-RestMethod http://127.0.0.1:8742/api -TimeoutSec 2; if($snapshot.runs.Count -eq 9){break}}catch{};Start-Sleep -Seconds 1}
if($snapshot.runs.Count -ne 9){Get-Content browser.log -Tail 14;throw 'Browser server unavailable'}
node scripts/check.cjs
if($LASTEXITCODE){exit 1}
node scripts/workbench-check.cjs
exit $LASTEXITCODE
}finally{if(!$testProcess.HasExited){Stop-Process -Id $testProcess.Id}}
