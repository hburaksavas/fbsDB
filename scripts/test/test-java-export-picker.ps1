param([switch]$SkipBuild,[switch]$Manual)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$oldSettings=$env:FBSDB_JAVA_SETTINGS_PATH
$process=$null
Push-Location $repo
try {
    if(!$SkipBuild){& ./gradlew.bat build;if($LASTEXITCODE -ne 0){throw 'Java build failed.'}}
    $directory=Join-Path $repo ('.artifacts/java-export-picker/'+[Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    $env:FBSDB_JAVA_SETTINGS_PATH=Join-Path $directory 'settings.json'
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$listener.Start();$port=$listener.LocalEndpoint.Port;$listener.Stop()
    $jar=Join-Path $repo 'build/libs/fbsdb.jar';$profile=Join-Path $directory 'webview2'
    $arguments=@(('"-Dorg.eclipse.swt.browser.EdgeDataDir='+$profile+'"'),('-Dorg.eclipse.swt.browser.EdgeArgs=--remote-debugging-port='+$port),'-jar',('"'+$jar+'"'))
    $visibility=if($Manual){'Normal'}else{'Hidden'}
    $process=Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle $visibility -PassThru
    $driver=if($Manual){'manual'}else{$process.Id}
    & node tests/java-export-picker.mjs "http://127.0.0.1:$port" $directory $driver
    if($LASTEXITCODE -ne 0){throw 'Native export picker fixture failed.'}
    Write-Output ('Native export report: '+(Join-Path $directory 'report.json'))
} finally {
    if($process -and !$process.HasExited){Stop-Process -Id $process.Id;$process.WaitForExit(10000)|Out-Null}
    $env:FBSDB_JAVA_SETTINGS_PATH=$oldSettings
    Pop-Location
}
