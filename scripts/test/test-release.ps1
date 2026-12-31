# Everything a release needs to pass on the release owner's machine. Needs JDK 21, WebView2 and a local FREEPDB1.
$ErrorActionPreference = 'Stop'
Push-Location (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
try {
    $steps = [ordered]@{
        'Build and host checks' = { ./gradlew.bat build }
        'JavaScript tests' = { npm test }
        'Bridge types' = { npm run typecheck:bridge }
        'Domain types' = { npm run typecheck:domain }
        'Load smoke budgets' = { npm run test:load -- --profile smoke --enforce-budgets }
        'Result layout' = { npm run test:ui }
        'Interface suites' = { npm run test:desktop }
        'Restart recovery' = { powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test/test-java-desktop-restart.ps1 -SkipBuild }
        'Crash recovery' = { powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test/test-java-desktop-restart.ps1 -SkipBuild -Crash }
        'Oracle through the window' = { powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test/test-java-oracle.ps1 -Desktop }
        'Interface flow' = { powershell -NoProfile -ExecutionPolicy Bypass -File scripts/test/test-java-oracle.ps1 -Flow }
    }
    foreach ($step in $steps.GetEnumerator()) {
        Write-Host "== $($step.Key)"
        & $step.Value
        if ($LASTEXITCODE -ne 0) { throw "$($step.Key) failed." }
    }
    Get-Content build/libs/fbsdb.jar.sha256
}
finally { Pop-Location }
