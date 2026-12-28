param([switch]$Desktop,[switch]$Flow,[switch]$WindowTransfer,[switch]$ExportPicker,[switch]$RuntimePlan,[switch]$DatabaseTools,[switch]$CommandWindow,[ValidateRange(0,100)][int]$Samples=0)
if($Samples){
    if($RuntimePlan -or $ExportPicker -or $WindowTransfer){throw 'Collect performance samples separately.'}
    $Desktop=$true
}
if($WindowTransfer -and $ExportPicker){throw 'Run the transfer and export fixtures separately.'}
if($Flow -and ($WindowTransfer -or $ExportPicker -or $RuntimePlan -or $Samples)){throw 'Run the interface flow separately.'}
if($CommandWindow -and ($WindowTransfer -or $ExportPicker -or $Flow -or $DatabaseTools -or $RuntimePlan -or $Samples)){throw 'Run the command window checks separately.'}
if($WindowTransfer -or $ExportPicker -or $Flow -or $CommandWindow){$Desktop=$true}
if($DatabaseTools -and ($WindowTransfer -or $ExportPicker -or $Flow -or $RuntimePlan -or $Samples)){throw 'Run the database tools checks separately.'}
if($RuntimePlan -and ($WindowTransfer -or $ExportPicker)){throw 'Run cursor plan checks separately from transfer and export fixtures.'}
$ErrorActionPreference = 'Stop'
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$testUser = 'FBSJ_' + [Guid]::NewGuid().ToString('N').Substring(0,16).ToUpperInvariant()
$testPassword = 'T' + [Guid]::NewGuid().ToString('N') + 'a9'
$names = @('FBSDB_TEST_USER','FBSDB_TEST_PASSWORD','FBSDB_ORACLE_HOST','FBSDB_ORACLE_PORT','FBSDB_ORACLE_SERVICE','FBSDB_JAVA_SETTINGS_PATH','FBSDB_TEST_MONITOR','FBSDB_TEST_TOOLS_ONLY')
$previous = @{}
foreach ($name in $names) { $previous[$name] = [Environment]::GetEnvironmentVariable($name,'Process') }
$created = $false
$desktopProcess = $null
Push-Location $repo
try {
    $runDirectory = Join-Path $repo ('.artifacts/' + $(if($Desktop){'java-desktop/'}else{'java-oracle/'}) + [Guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $runDirectory -Force | Out-Null
    $env:FBSDB_JAVA_SETTINGS_PATH = Join-Path $runDirectory 'settings.json'
    if($Desktop) {
        $fileDirectory=Join-Path $runDirectory 'files'
        New-Item -ItemType Directory -Path $fileDirectory -Force | Out-Null
        # Windows PowerShell 5 reads BOM-less scripts with the system code page.
        # Build the Unicode fixture explicitly so both PowerShell editions agree.
        $unicodeFileName = [string][char]0x00e7 + 'al' + [char]0x0131 + [char]0x015f + 'ma.sql'
        [IO.File]::WriteAllText((Join-Path $fileDirectory $unicodeFileName),"SELECT 'initial file' FROM dual")
        $initialSettings=@{fbsdbSettingsVersion=2;lastWorkspace=$fileDirectory;recentWorkspaces=@($fileDirectory);workspaceCatalog=@(@{id="fixture-workspace";path=$fileDirectory;name="UI fixture";description="";pinned=$false})} | ConvertTo-Json -Depth 8
        if($Flow) {
            # The flow test listens on this port and passes the connection on to Oracle, so that it can cut it.
            $relayProbe=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0);$relayProbe.Start();$relayPort=$relayProbe.LocalEndpoint.Port;$relayProbe.Stop()
            $initialSettings=@{fbsdbSettingsVersion=2;connectionProfiles=@(@{id='flow';name='FBSDB_LOCAL';method='basic';host='127.0.0.1';port=[string]$relayPort;service='FREEPDB1';targetType='service';environment='TEST';user=''})} | ConvertTo-Json -Depth 8
        }
        [IO.File]::WriteAllText($env:FBSDB_JAVA_SETTINGS_PATH,$initialSettings)
    }
    $planGrants = if($RuntimePlan) {
        ('session','sql','sql_plan','sql_plan_statistics_all' | ForEach-Object { 'grant select on sys.v_$' + $_ + " to $testUser;" }) -join [Environment]::NewLine
        "create table $testUser.FBSJ_PARENT (id number primary key, note varchar2(40));"
        "create table $testUser.FBSJ_CHILD (pid number, constraint FBSJ_FK foreign key(pid) references $testUser.FBSJ_PARENT(id));"
        "insert into $testUser.FBSJ_PARENT values(7,'fixture');"
        "insert into $testUser.FBSJ_CHILD values(7);"
        "commit;"
    }
    # The monitor checks look at and end only sessions of this temporary user.
    if($DatabaseTools){
        $planGrants="grant select_catalog_role, alter system, create view, create job to $testUser;"
        if($Desktop){
            # A second schema holds the structure that the comparison brings the first one to. Nobody can log on to it.
            $planGrants+=@"

create user ${testUser}_B no authentication quota 1M on USERS;
create table ${testUser}_B.BOSS (id number constraint BOSS_PK primary key, title varchar2(30 char) not null);
create table ${testUser}_B.STAFF (id number constraint STAFF_PK primary key, name varchar2(60 char) not null, salary number(10,2) default 0, hired date, boss_id number constraint STAFF_BOSS_FK references ${testUser}_B.BOSS(id) on delete set null, constraint STAFF_PAY check (salary >= 0));
create index ${testUser}_B.STAFF_HIRE on ${testUser}_B.STAFF (upper(name), hired desc);
comment on column ${testUser}_B.STAFF.name is 'The person''s name';
alter session set current_schema=${testUser}_B;
create view STAFF_V as select id, name from STAFF;
alter session set current_schema=SYS;
create sequence ${testUser}_B.STAFF_S increment by 5 cache 40;
create procedure ${testUser}_B.HIRE(p_id in number) as begin dbms_output.put_line(p_id); end;
/
grant select on ${testUser}_B.BOSS to $testUser;
grant select on ${testUser}_B.STAFF to $testUser;
grant select on ${testUser}_B.STAFF_V to $testUser;
grant select on ${testUser}_B.STAFF_S to $testUser;
grant execute on ${testUser}_B.HIRE to $testUser;
create table $testUser.STAFF (id number, name varchar2(20 char), salary number(10,2));
"@
        }
        $env:FBSDB_TEST_MONITOR='true';$env:FBSDB_TEST_TOOLS_ONLY='true'
    }
    $planGrants=$planGrants -join [Environment]::NewLine
    $setup = @"
whenever sqlerror exit failure
set echo off feedback off verify off
declare pdb_open_mode varchar2(20);
begin
  select open_mode into pdb_open_mode from v`$pdbs where name = 'FREEPDB1';
  if pdb_open_mode = 'MOUNTED' then execute immediate 'alter pluggable database FREEPDB1 open'; end if;
end;
/
alter session set container = FREEPDB1;
create user $testUser identified by "$testPassword" default tablespace USERS quota 16M on USERS;
grant create session, create table, create sequence, create procedure, create type, create trigger, debug connect session to $testUser;
$planGrants
create table $testUser.FBSJ_UI (n number);
create procedure $testUser.FBSJ_TEST_P(p_n in number) as
begin
  if p_n < 0 then raise_application_error(-20041, 'Negative procedure input'); end if;
  dbms_output.put_line('Procedure accepted');
end;
/
create package $testUser.FBSJ_CALLS as
  function twice(p_n in number) return number;
  function twice(p_text in varchar2, p_suffix in varchar2 default '!') return varchar2;
end;
/
create package body $testUser.FBSJ_CALLS as
  function twice(p_n in number) return number is
  begin
    if p_n < 0 then raise_application_error(-20042, 'Negative function input'); end if;
    return p_n * 2;
  end;
  function twice(p_text in varchar2, p_suffix in varchar2 default '!') return varchar2 is
  begin return p_text || p_text || p_suffix; end;
end;
/
exit
"@
    # Keep generated credentials out of tool output, including SQL*Plus error excerpts.
    $setupResult = $setup | & sqlplus -L -s '/ as sysdba' 2>&1
    $created = $true
    if ($LASTEXITCODE -ne 0) { throw 'Could not provision the isolated FREEPDB1 test schema using local SYSDBA.' }
    $env:FBSDB_TEST_USER = $testUser
    $env:FBSDB_TEST_PASSWORD = $testPassword
    $env:FBSDB_ORACLE_HOST = 'localhost'
    $env:FBSDB_ORACLE_PORT = '1521'
    $env:FBSDB_ORACLE_SERVICE = 'FREEPDB1'
    if ($Desktop) {
        & .\gradlew.bat build
        if ($LASTEXITCODE -ne 0) { throw 'Java build failed.' }
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,0)
        $listener.Start()
        $debugPort = $listener.LocalEndpoint.Port
        $listener.Stop()
        $jarPath = Join-Path $repo 'build/libs/fbsdb.jar'
        $profilePath = Join-Path $runDirectory 'webview2'
        $arguments = @(
            ('"-Dorg.eclipse.swt.browser.EdgeDataDir=' + $profilePath + '"'),
            ('-Dorg.eclipse.swt.browser.EdgeArgs=--remote-debugging-port=' + $debugPort),
            '-jar', ('"' + $jarPath + '"'))
        if($WindowTransfer){$arguments+='--two-windows'}
        if($Samples) {
            $measurements=@()
            $javaPath=(Get-Command java).Source
            for($i=1;$i -le $Samples;$i++){
                $start=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
                $desktopProcess=Start-Process -FilePath $javaPath -ArgumentList $arguments -WindowStyle Hidden -PassThru
                $sample=& node tests/java-performance.mjs "http://127.0.0.1:$debugPort" $start
                if($LASTEXITCODE -ne 0){throw "Measurement failed at launch $i."}
                $measurements+=($sample | ConvertFrom-Json)
                Write-Host "Launch $i $sample"
                if(!$desktopProcess.WaitForExit(10000)){throw 'Performance fixture did not exit.'}
            }
            $p95=@{}
            foreach($metric in 'editorMs','connectAndSelectMs','schemaMs'){
                $p95[$metric]=@($measurements.$metric | Sort-Object)[[Math]::Ceiling($Samples*0.95)-1]
            }
            $report=@{samples=$measurements;p95=$p95;processors=[Environment]::ProcessorCount;cpu=(Get-CimInstance Win32_Processor | Select-Object -First 1 -ExpandProperty Name);os=[Environment]::OSVersion.VersionString;network='localhost';profile='First launch fresh, subsequent launches reuse WebView2 data';sha256=(Get-FileHash $jarPath).Hash}
            $path=Join-Path $runDirectory 'performance.json'
            [IO.File]::WriteAllText($path,($report | ConvertTo-Json -Depth 5))
            Write-Host "Performance report $path"
        } elseif($Flow) {
            # A hidden window gets almost no animation frames, and the editor places its caret in one.
            $arguments[1]='"'+$arguments[1]+' --disable-backgrounding-occluded-windows --disable-features=CalculateNativeWinOcclusion"'
            $desktopProcess = Start-Process -FilePath (Get-Command javaw).Source -ArgumentList $arguments -PassThru
            & node tests/oracle-flow-native.mjs "http://127.0.0.1:$debugPort" $runDirectory $relayPort 1521
        } elseif($DatabaseTools) {
            $desktopProcess = Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru
            & node tests/database-tools-native.mjs "http://127.0.0.1:$debugPort" $runDirectory $desktopProcess.Id
        } else {
            $desktopProcess = Start-Process -FilePath (Get-Command java).Source -ArgumentList $arguments -WindowStyle Hidden -PassThru
            & node tests/java-desktop-oracle.mjs "http://127.0.0.1:$debugPort" $runDirectory $WindowTransfer.IsPresent $desktopProcess.Id $ExportPicker.IsPresent $RuntimePlan.IsPresent $CommandWindow.IsPresent
        }
    } else {
        & .\gradlew.bat oracleSmoke
    }
    if ($LASTEXITCODE -ne 0) { throw 'Java live Oracle regression failed.' }
} finally {
    try {
        if ($desktopProcess -and !$desktopProcess.HasExited) {
            Stop-Process -Id $desktopProcess.Id
            $desktopProcess.WaitForExit(10000) | Out-Null
        }
        if ($created) {
            $cleanup = @"
whenever sqlerror exit failure
set echo off feedback off
alter session set container = FREEPDB1;
begin
  execute immediate 'drop user $testUser cascade';
exception when others then
  if sqlcode != -1918 then raise; end if;
end;
/
begin
  execute immediate 'drop user ${testUser}_B cascade';
exception when others then
  if sqlcode != -1918 then raise; end if;
end;
/
exit
"@
            $cleanupResult = $cleanup | & sqlplus -L -s '/ as sysdba' 2>&1
            if ($LASTEXITCODE -ne 0) { throw "Could not remove isolated test schema $testUser. Cleanup detail: $cleanupResult" }
            Write-Host 'Isolated Oracle test schema removed.'
        }
    } finally {
        foreach ($name in $names) { [Environment]::SetEnvironmentVariable($name,$previous[$name],'Process') }
        Pop-Location
    }
}
