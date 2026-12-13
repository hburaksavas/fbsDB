param([switch]$SkipBuild,[switch]$MultiWindowCrash,[string]$PreviousJar,[string]$CandidateJar)
if($PreviousJar -and $MultiWindowCrash){throw 'Run upgrade and crash recovery separately.'}
$ErrorActionPreference='Stop'
$repo=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$oldSettings=$env:FBSDB_JAVA_SETTINGS_PATH
$process=$null
Push-Location $repo
try {
    if(!$SkipBuild){& ./gradlew.bat build;if($LASTEXITCODE -ne 0){throw 'Java build failed.'}}
    $directory=Join-Path $repo ('.artifacts/java-restart/'+[Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $directory -Force | Out-Null
    $env:FBSDB_JAVA_SETTINGS_PATH=Join-Path $directory 'settings.json'
    $listener=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$listener.Start();$port=$listener.LocalEndpoint.Port;$listener.Stop()
    $jar=Join-Path $repo 'build/libs/fbsdb.jar'
    if($CandidateJar){$jar=(Resolve-Path -LiteralPath $CandidateJar).Path}
    if($PreviousJar){
        $PreviousJar=(Resolve-Path -LiteralPath $PreviousJar).Path
        foreach($file in @($PreviousJar,$jar)){
            $digest=(Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
            if(((Get-Content -LiteralPath ($file+'.sha256') -Raw).Trim() -split '\s+')[0] -ne $digest){throw 'JAR checksum mismatch.'}
        }
        if((Get-FileHash $PreviousJar).Hash -eq (Get-FileHash $jar).Hash){throw 'Choose two different builds.'}
    }
    $profile=Join-Path $directory 'webview2'
    $arguments=@(('"-Dorg.eclipse.swt.browser.EdgeDataDir='+$profile+'"'),('-Dorg.eclipse.swt.browser.EdgeArgs=--remote-debugging-port='+$port),'-jar',('"'+$jar+'"'))
    if($MultiWindowCrash){$arguments+='--two-windows'}
    $test=if($MultiWindowCrash){'tests/java-window-recovery.mjs'}else{'tests/java-desktop-restart.mjs'}
    $phases=@('seed')
    if($MultiWindowCrash){$phases+='pending'}
    foreach($phase in $phases){
        if($PreviousJar){$arguments[3]='"'+$PreviousJar+'"'}
        $process=Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru
        & node $test "http://127.0.0.1:$port" $directory $phase
        if($LASTEXITCODE -ne 0){throw "Restart phase failed ($phase)."}
        if($MultiWindowCrash){
            if($process.HasExited){throw 'Isolated desktop exited before the crash test.'}
            $process.Kill()
        }
        if(!$process.WaitForExit(15000)){throw 'Isolated desktop did not exit.'}
    }
    if($PreviousJar){
        $backup=Join-Path $directory 'backup'
        New-Item -ItemType Directory -Path $backup | Out-Null
        Copy-Item -LiteralPath $env:FBSDB_JAVA_SETTINGS_PATH -Destination $backup
        # Preserve draft storage only. Browser caches are transient and can outlive the host.
        $storage=Join-Path $profile 'EBWebView/Default/Local Storage'
        $savedProfile=Join-Path $backup 'webview2/EBWebView/Default'
        New-Item -ItemType Directory -Path $savedProfile -Force | Out-Null
        $deadline=[DateTime]::UtcNow.AddSeconds(15)
        do {
            try {
                $lock=[IO.File]::Open((Join-Path $storage 'leveldb/LOCK'),'Open','Read','None')
                $lock.Dispose()
                break
            } catch {
                if([DateTime]::UtcNow -gt $deadline){throw}
                Start-Sleep -Milliseconds 250
            }
        }while($true)
        Copy-Item -LiteralPath $storage -Destination $savedProfile -Recurse
        $arguments[3]='"'+$jar+'"'
    }
    $process=Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru
    & node $test "http://127.0.0.1:$port" $directory restore
    if($LASTEXITCODE -ne 0){throw 'Restart restore failed.'}
    if($PreviousJar){
        & node tests/java-desktop-restart.mjs "http://127.0.0.1:$port" $directory close
        if($LASTEXITCODE -ne 0 -or !$process.WaitForExit(15000)){throw 'Upgraded app did not close.'}
        Copy-Item -LiteralPath (Join-Path $directory 'restart-report.json') -Destination (Join-Path $directory 'upgrade-report.json')
        $restore=Join-Path $directory 'rollback'
        Copy-Item -LiteralPath $backup -Destination $restore -Recurse
        $env:FBSDB_JAVA_SETTINGS_PATH=Join-Path $restore 'settings.json'
        $arguments[0]='"-Dorg.eclipse.swt.browser.EdgeDataDir='+(Join-Path $restore 'webview2')+'"'
        $arguments[3]='"'+$PreviousJar+'"'
        $process=Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru
        & node tests/java-desktop-restart.mjs "http://127.0.0.1:$port" $directory restore
        if($LASTEXITCODE -ne 0){throw 'Rollback from backup failed.'}
        Copy-Item -LiteralPath (Join-Path $directory 'restart-report.json') -Destination (Join-Path $directory 'rollback-report.json')
        Write-Host 'PASS Previous JAR, candidate recovery and rollback from isolated settings and WebView2 backup.'
    }
    Write-Output ('Restart report: '+(Join-Path $directory 'restart-report.json'))
} finally {
    if($process -and !$process.HasExited){Stop-Process -Id $process.Id;$process.WaitForExit(10000)|Out-Null}
    $env:FBSDB_JAVA_SETTINGS_PATH=$oldSettings
    Pop-Location
}
