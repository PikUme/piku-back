# 실제 서비스 없이 배포의 교체 순서와 중복 방지를 검사한다.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$script:Root = $root
$directory = Join-Path ([IO.Path]::GetTempPath()) ('deploy-test-' + [guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($directory)
try {
    . (Join-Path $PSScriptRoot '../Deploy.ps1') -StateDirectory $directory

    function Assert-That {
        param([bool]$Condition, [string]$Message)
        if (-not $Condition) { throw $Message }
    }
    function Assert-Throws {
        param([scriptblock]$Operation)
        $threw = $false
        try { $null = & $Operation } catch { $threw = $true }
        Assert-That $threw 'Expected failure'
    }

    $script:toolCalls = 0
    function Invoke-Tool {
        $script:toolCalls++
        throw 'External tools are disabled in tests'
    }
    Assert-Throws { Invoke-Compose @('stop', '-t', '120', 'app') }
    Assert-Throws { Invoke-Compose @('up', '-d', 'prod-db') }
    Assert-Throws { Invoke-Compose @('down', '-v') }
    Assert-Throws { Invoke-Compose @('pull', 'app') }

    Assert-That ($script:toolCalls -eq 0) 'Rejected commands reached an external tool'
    $env:FIREBASE_CREDENTIALS_PATH = $null
    Assert-Throws { Assert-FirebasePath }
    $firebase = Join-Path $directory 'fixture.bin'
    [IO.File]::WriteAllText($firebase, '')
    $env:FIREBASE_CREDENTIALS_PATH = $firebase
    $script:fixtureValues = @{}
    foreach ($key in $script:AppKeys) { $script:fixtureValues[$key] = 'test-' + $key }
    $script:RuntimeProvider = { return $script:fixtureValues }
    Initialize-AppRuntime
    Assert-That ($env:PROD_DB_USERNAME -ceq $script:fixtureValues['PROD_DB_USERNAME']) 'Runtime values not applied'
    Clear-AppRuntime
    $script:RuntimeProvider = { return @{} }
    Assert-Throws { Initialize-AppRuntime }
    Clear-AppRuntime
    $script:RuntimeProvider = { return $script:fixtureValues }

    function docker {
        $script:dbCommand = $args -join ' '
        $script:dbInput = @($input) -join ''
        $global:LASTEXITCODE = 0
        '1'
    }
    Initialize-AppRuntime
    Assert-AppDatabaseRead ('a' * 64)
    Assert-That ($script:dbCommand -like '*SELECT 1*' -and $script:dbCommand -notlike '*flyway*') 'Unexpected DB probe'
    Assert-That ($script:dbCommand -notlike '*test-PROD_DB_PASSWORD*' -and $script:dbInput -like '*test-PROD_DB_PASSWORD*') 'DB credentials must use stdin'
    Clear-AppRuntime

    # 숫자 버전과 정식 발행 조건을 임시 릴리스 목록으로 검사한다.
    $script:releasePages = @(@(
        @{ tag_name = 'v1.9.9'; draft = $false; prerelease = $false; immutable = $true; assets = @(@{ name = 'deployment.json' }) },
        @{ tag_name = 'v1.10.0'; draft = $false; prerelease = $false; immutable = $true; assets = @(@{ name = 'deployment.json' }) },
        @{ tag_name = 'v9.0.0'; draft = $true; prerelease = $false; immutable = $true; assets = @(@{ name = 'deployment.json' }) },
        @{ tag_name = 'v8.0.0'; draft = $false; prerelease = $true; immutable = $true; assets = @(@{ name = 'deployment.json' }) },
        @{ tag_name = 'v7.0.0'; draft = $false; prerelease = $false; immutable = $false; assets = @(@{ name = 'deployment.json' }) },
        @{ tag_name = 'v6.0.0'; draft = $false; prerelease = $false; immutable = $true; assets = @() },
        @{ tag_name = 'v5.0.0-rc1'; draft = $false; prerelease = $false; immutable = $true; assets = @(@{ name = 'deployment.json' }) }
    ))
    function Invoke-Tool { return (ConvertTo-Json -InputObject $script:releasePages -Depth 6 -Compress) }
    Assert-That ((Get-LatestTag '1.0.0') -ceq 'v1.10.0') 'Incorrect release ordering or filtering'
    Assert-That (-not (Get-LatestTag '1.10.0')) 'Same version returned'

    # 상태 판정은 최상위 JSON 객체와 문자열 UP만 허용한다.
    Assert-AppHealthResponse '{"status":"UP"}'
    foreach ($body in @(
        '{"status":[]}',
        '{"status":["UP"]}',
        '[{"status":"UP"}]',
        '[]'
    )) {
        Assert-Throws { Assert-AppHealthResponse $body }
    }

    # 릴리스 파일과 이미지 참조는 임시 응답으로 검증한다.
    $script:fixtureCommit = 'a' * 40
    $script:fixtureManifest = @{ schemaVersion = 2; version = '1.0.0'; image = $script:ImageName
        commit = $script:fixtureCommit; digest = 'sha256:' + ('b' * 64) }
    function Invoke-Tool {
        param($Tool, [string[]]$Arguments)
        if ($Tool -ceq 'docker') {
            $script:composeArguments = $Arguments
            return ''
        }
        $command = $Arguments -join ' '
        if ($Arguments[0] -ceq 'release') {
            $index = [Array]::IndexOf($Arguments, '--dir')
            [IO.File]::WriteAllText((Join-Path $Arguments[$index + 1] 'deployment.json'), $script:manifestJson)
            return ''
        }
        if ($command -like '*git/ref/tags/*') {
            return (@{ object = @{ type = 'commit'; sha = $script:fixtureCommit } } | ConvertTo-Json -Compress)
        }
        $release = @{ draft = $false; prerelease = $false; immutable = $true; tag_name = 'v1.0.0'
            published_at = 'fixture'; assets = @(@{ name = 'deployment.json'; state = 'uploaded'
                digest = 'sha256:' + (Get-Sha256 $script:manifestJson) }) }
        return ($release | ConvertTo-Json -Depth 5 -Compress)
    }
    $script:manifestJson = $script:fixtureManifest | ConvertTo-Json -Compress
    $manifest = Get-ReleaseManifest 'v1.0.0'
    Assert-That ($manifest.commit -ceq $script:fixtureCommit -and $manifest.digest -ceq $script:fixtureManifest.digest) 'Release binding failed'
    $validManifestJson = $script:manifestJson
    $script:manifestJson = '[' + $validManifestJson + ']'
    Assert-Throws { Get-ReleaseManifest 'v1.0.0' }
    $script:manifestJson = $validManifestJson
    Assert-Throws { Get-ReleaseManifest 'v2147483648.0.0' }
    $script:fixtureManifest.commit = 'c' * 40
    $script:manifestJson = $script:fixtureManifest | ConvertTo-Json -Compress
    Assert-Throws { Get-ReleaseManifest 'v1.0.0' }
    $script:fixtureManifest.commit = $script:fixtureCommit
    foreach ($case in @(
        @{ key = 'schemaVersion'; value = $true },
        @{ key = 'schemaVersion'; value = '2' },
        @{ key = 'schemaVersion'; value = 2.5 },
        @{ key = 'version'; value = $true },
        @{ key = 'image'; value = $true },
        @{ key = 'commit'; value = $true },
        @{ key = 'digest'; value = $true }
    )) {
        $original = $script:fixtureManifest[$case.key]
        $script:fixtureManifest[$case.key] = $case.value
        $script:manifestJson = $script:fixtureManifest | ConvertTo-Json -Compress
        Assert-Throws { Get-ReleaseManifest 'v1.0.0' }
        $script:fixtureManifest[$case.key] = $original
    }
    $script:fixtureManifest.Remove('image')
    $script:fixtureManifest['Image'] = $script:ImageName
    $script:manifestJson = $script:fixtureManifest | ConvertTo-Json -Compress
    Assert-Throws { Get-ReleaseManifest 'v1.0.0' }
    $script:fixtureManifest.Remove('Image')
    $script:fixtureManifest['image'] = $script:ImageName
    $script:fixtureManifest.extra = 'unsupported'
    $script:manifestJson = $script:fixtureManifest | ConvertTo-Json -Compress
    Assert-Throws { Get-ReleaseManifest 'v1.0.0' }
    Initialize-AppRuntime
    $null = Invoke-Compose @('up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'app')
    Assert-That (($script:composeArguments -join ' ') -like '*up -d --no-deps --no-build --pull never app') 'Unsafe compose command'
    Assert-That ($script:composeArguments -contains (Join-Path $script:Root 'docker-compose.prod.yml')) 'Wrong compose file'
    Clear-AppRuntime

    $script:steps = @()
    $script:failure = ''
    $script:latest = 'v1.0.0'
    function Record-Step {
        param([string]$Name)
        $script:steps += $Name
        if ($script:failure -ceq $Name) { throw 'Fixture failure' }
    }
    function Get-LatestTag { param($Current) if ([version]$script:latest.Substring(1) -gt [version]$Current) { $script:latest } }
    function Get-ReleaseManifest {
        param($Tag)
        $number = [int]$Tag.Substring(1, 1)
        return @{ version = $Tag.Substring(1); commit = ([string]$number * 40); digest = 'sha256:' + ([string]$number * 64) }
    }
    function Assert-Ancestry { param($Previous, $Next) Record-Step 'ancestry' }
    function Initialize-AppRuntime { Record-Step 'runtime' }
    function Assert-AppRuntime { Record-Step 'preflight' }
    function Get-InfraIdentity { return 'db,redis,minio' }
    function Invoke-Compose { param($Arguments) if (($Arguments -join ' ') -cne 'pull app') { throw 'Unexpected compose command' }; Record-Step 'pull' }
    function Assert-Image { param($Manifest) Record-Step 'image' }
    function Get-AppConfigHash { param($Reference) return 'hash' }
    function Set-App { param($Manifest) Record-Step 'replace' }
    function Wait-App { param($Manifest) Record-Step 'verify' }
    function Assert-AppConfiguration { param($Manifest, $ExpectedHash) Record-Step 'configuration' }
    function Assert-Infrastructure { Record-Step 'infrastructure' }

    Assert-That ((Invoke-Deployment) -eq 1) 'Initial tag must be explicit'
    Assert-That ((Invoke-Deployment -Tag 'v2147483648.0.0') -eq 1) 'Oversized initial tag must fail'
    Assert-That (-not (Test-Path (Join-Path $directory 'attempt.json'))) 'Invalid initial tag was recorded'
    Assert-That ((Invoke-Deployment -Tag 'v1.0.0') -eq 0) 'Initial deployment failed'
    Assert-That (($script:steps -join ',') -ceq 'runtime,preflight,pull,image,replace,verify,configuration,infrastructure') 'Unexpected first deployment order'

    $script:steps = @()
    $script:latest = 'v2.0.0'
    $script:failure = 'verify'
    Assert-That ((Invoke-Deployment) -eq 1) 'Verification failure must fail deployment'
    Assert-That (($script:steps -join ',') -ceq 'ancestry,runtime,preflight,pull,image,replace,verify') 'Failure triggered unexpected steps'
    $record = Get-Content (Join-Path $directory 'attempt.json') -Raw | ConvertFrom-Json
    Assert-That ($record.version -ceq '2.0.0') 'Failed replacement attempt not recorded'
    $script:steps = @()
    $script:failure = ''
    Assert-That ((Invoke-Deployment) -eq 0 -and $script:steps.Count -eq 0) 'Same version was attempted again'
    $script:latest = 'v3.0.0'
    Assert-That ((Invoke-Deployment) -eq 0) 'Higher version must deploy after failure'
    Assert-That (($script:steps -join ',') -ceq 'ancestry,runtime,preflight,pull,image,replace,verify,configuration,infrastructure') 'Higher version required previous app'

    $script:steps = @()
    $script:latest = 'v4.0.0'
    $script:failure = 'preflight'
    Assert-That ((Invoke-Deployment) -eq 1) 'Preflight failure must fail deployment'
    $record = Get-Content (Join-Path $directory 'attempt.json') -Raw | ConvertFrom-Json
    Assert-That ($record.version -ceq '3.0.0' -and 'replace' -notin $script:steps) 'Preflight failure changed attempt'
    $script:failure = 'replace'
    Assert-That ((Invoke-Deployment) -eq 1) 'Replacement failure must fail deployment'
    $record = Get-Content (Join-Path $directory 'attempt.json') -Raw | ConvertFrom-Json
    Assert-That ($record.version -ceq '4.0.0') 'Replacement failure was not recorded'
    $events = Get-Content (Join-Path $directory 'events.jsonl') -Raw
    Assert-That ($events -notmatch 'test-PROD_DB_PASSWORD' -and $events -notmatch 'Fixture failure') 'Unsafe event output'
    # 로그인과 2분 주기, 중복 방지 및 기존 작업 교체 조건을 검사한다.
    $global:Pik69ExistingTask = $null
    $global:Pik69RegisteredTask = $null
    function Get-ScheduledTask { [CmdletBinding()] param($TaskName) return $global:Pik69ExistingTask }
    function New-ScheduledTaskSettingsSet {
        param($MultipleInstances, [switch]$StartWhenAvailable, $ExecutionTimeLimit)
        return @{ MultipleInstances = $MultipleInstances; StartWhenAvailable = [bool]$StartWhenAvailable }
    }
    function New-ScheduledTaskTrigger {
        param([switch]$Once, [switch]$AtLogOn, $User, $At, $RepetitionInterval)
        return @{ Once = [bool]$Once; AtLogOn = [bool]$AtLogOn; User = $User; Interval = $RepetitionInterval }
    }
    function New-ScheduledTaskPrincipal { param($UserId, $LogonType, $RunLevel) return @{ UserId = $UserId } }
    function whoami { $global:LASTEXITCODE = 0; return 'fixture-user' }
    function Register-ScheduledTask {
        param($TaskName, $Action, $Trigger, $Settings, $Principal, [switch]$Force)
        $global:Pik69RegisteredTask = @{ Trigger = $Trigger; Settings = $Settings; Force = [bool]$Force }
    }
    $register = Join-Path $PSScriptRoot '../Register-DeployTask.ps1'
    & $register -Action @{ fixture = $true }
    Assert-That ($global:Pik69RegisteredTask.Trigger[0].Once -and $global:Pik69RegisteredTask.Trigger[0].Interval.TotalMinutes -eq 2 -and
        $global:Pik69RegisteredTask.Trigger[1].AtLogOn -and $global:Pik69RegisteredTask.Trigger[1].User -ceq 'fixture-user' -and
        $global:Pik69RegisteredTask.Settings.MultipleInstances -ceq 'IgnoreNew' -and $global:Pik69RegisteredTask.Settings.StartWhenAvailable) 'Incorrect task settings'
    $global:Pik69ExistingTask = @{ Name = 'fixture' }
    $global:Pik69RegisteredTask = $null
    Assert-Throws { & $register -Action @{ fixture = $true } }
    Assert-That (-not $global:Pik69RegisteredTask) 'Existing task replaced without permission'
    & $register -Action @{ fixture = $true } -Replace
    Assert-That ($global:Pik69RegisteredTask.Force) 'Task replacement not propagated'

    'Windows deployment tests passed'
} finally {
    Clear-AppRuntime
    Remove-Variable Pik69ExistingTask, Pik69RegisteredTask -Scope Global -ErrorAction SilentlyContinue
    Remove-Item -LiteralPath $directory -Recurse -Force
}
