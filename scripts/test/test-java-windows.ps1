param([switch]$SkipBuild,[switch]$SecondFirst,[switch]$NewWindow)
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$oldSettings=$env:FBSDB_JAVA_SETTINGS_PATH
$process=$null
Push-Location $repo
try {
    if(!$SkipBuild){& ./gradlew.bat build;if($LASTEXITCODE -ne 0){throw 'Java build failed.'}}
    $directory=Join-Path $repo ('.artifacts/java-windows/'+[Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    $env:FBSDB_JAVA_SETTINGS_PATH=Join-Path $directory 'settings.json'
    $files=Join-Path $directory 'files'
    New-Item -ItemType Directory -Path $files | Out-Null
    [IO.File]::WriteAllText((Join-Path $files 'protected.sql'),'SELECT 904 FROM dual')
    [IO.File]::WriteAllText($env:FBSDB_JAVA_SETTINGS_PATH,(@{fbsdbSettingsVersion=2;lastWorkspace=$files;recentWorkspaces=@($files)} | ConvertTo-Json))
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$listener.Start();$port=$listener.LocalEndpoint.Port;$listener.Stop()
    $jar=Join-Path $repo 'build/libs/fbsdb.jar'
    $profile=Join-Path $directory 'webview2'
    $arguments=@(('"-Dorg.eclipse.swt.browser.EdgeDataDir='+$profile+'"'),('-Dorg.eclipse.swt.browser.EdgeArgs=--remote-debugging-port='+$port),'-jar',('"'+$jar+'"'))
    if(!$NewWindow){$arguments+='--two-windows'}
    $process=Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru
    $owner=if($SecondFirst){'second'}else{'main'}
    if($NewWindow){
        & node tests/java-new-window.mjs "http://127.0.0.1:$port" $directory $process.Id
    } else {
        & node tests/java-windows.mjs "http://127.0.0.1:$port" $directory $owner
    }
    if($LASTEXITCODE -ne 0){throw 'Two-window test failed.'}
    if(!$process.WaitForExit(15000)){throw "Last window did not exit."}
    Write-Output (Join-Path $directory 'report.json')
} finally {
    if($process -and !$process.HasExited){Stop-Process -Id $process.Id;$process.WaitForExit(10000)|Out-Null}
    $env:FBSDB_JAVA_SETTINGS_PATH=$oldSettings
    Pop-Location
}
