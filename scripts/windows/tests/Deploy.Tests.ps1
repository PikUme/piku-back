# 실제 서비스 없이 배포의 교체 순서와 중복 방지를 검사한다.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../../..')).Path
$script:Root = $root
$directory = Join-Path ([IO.Path]::GetTempPath()) ('deploy-test-' + [guid]::NewGuid().ToString())
[void][IO.Directory]::CreateDirectory($directory)
try {
    . (Join-Path $PSScriptRoot '../Deploy.ps1') -StateDirectory $directory

    function Get-Sha256 {
        param([string]$Text)
        [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($Text))).ToLowerInvariant()
    }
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
    function Assert-ComposeFailure {
        param([string[]]$Arguments, [string]$Expected)
        $reason = $null
        try { $null = Invoke-Compose $Arguments } catch { $reason = $_.Exception.Message }
        Assert-That ($reason -ceq $Expected) "Unexpected Compose diagnostic for $($Arguments -join ' ')"
        Assert-That ($script:toolCalls -eq 0) 'Rejected commands reached an external tool'
    }
    Assert-ComposeFailure @('pull', 'app') 'App runtime unavailable'
    $firebase = Join-Path $directory 'fixture.bin'
    [IO.File]::WriteAllText($firebase, '')
    $script:Root = $directory
    $env:GOOGLE_APPLICATION_CREDENTIALS = 'host-must-not-be-used.bin'
    $env:SERVER_PORT = '9999'
    $script:fixtureValues = @{ GOOGLE_APPLICATION_CREDENTIALS = 'fixture.bin' }
    foreach ($key in $script:RequiredAppKeys) { $script:fixtureValues[$key] = 'test-' + $key }
    $script:RuntimeProvider = { return $script:fixtureValues }
    foreach ($path in @($firebase, 'missing-fixture.bin', ' ')) {
        $script:fixtureValues['GOOGLE_APPLICATION_CREDENTIALS'] = $path
        Assert-Throws { Initialize-AppRuntime }
    }
    $script:fixtureValues.Remove('GOOGLE_APPLICATION_CREDENTIALS')
    Assert-Throws { Initialize-AppRuntime }
    $script:fixtureValues['GOOGLE_APPLICATION_CREDENTIALS'] = 'fixture.bin'
    Initialize-AppRuntime
    Assert-ComposeFailure @('stop', '-t', '120', 'app') 'Compose operation denied'
    Assert-ComposeFailure @('up', '-d', 'prod-db') 'Compose operation denied'
    Assert-ComposeFailure @('down', '-v') 'Compose operation denied'
    Assert-That ($script:AppServerPort -ceq '' -and $env:SERVER_PORT -ceq '9999') 'Missing port used host value'
    Clear-AppRuntime
    $script:fixtureValues['SERVER_PORT'] = ''
    Initialize-AppRuntime
    Assert-That ($script:AppServerPort -ceq '') 'Empty port must use Compose default'
    Clear-AppRuntime
    foreach ($port in @('0', '65536', '9000', 'abc', '80 ', '-1')) {
        $script:fixtureValues['SERVER_PORT'] = $port
        Assert-Throws { Initialize-AppRuntime }
    }
    $script:fixtureValues['SERVER_PORT'] = '18080'
    $script:fixtureValues['PUME_FEATURE_SETTING'] = 'fixture'
    $script:fixtureValues['NEW_APP_SETTING'] = '한글 $value "quoted"' + [char]10 + 'next'
    $script:RuntimeProvider = { return $script:fixtureValues }
    $previous = [Environment]::GetEnvironmentVariable('PROD_DB_USERNAME', 'Process')
    Initialize-AppRuntime
    Assert-That ([Environment]::GetEnvironmentVariable('PROD_DB_USERNAME', 'Process') -ceq $previous) 'Runtime leaked to process'
    $inputConfig = Get-AppComposeInput | ConvertFrom-Json -AsHashtable
    Assert-That (-not $inputConfig.services.app.environment.Contains('SERVER_PORT') -and $script:AppServerPort -ceq '18080' -and $env:SERVER_PORT -ceq '9999') 'Incorrect port separation'
    Assert-That (-not $inputConfig.services.app.environment.Contains('GOOGLE_APPLICATION_CREDENTIALS')) 'Host path leaked into app override'
    Assert-That ($script:AppFirebasePath -ceq 'fixture.bin' -and $env:GOOGLE_APPLICATION_CREDENTIALS -ceq 'host-must-not-be-used.bin') 'Incorrect host path'
    Assert-That ($inputConfig.services.Count -eq 1 -and $inputConfig.services.Contains('app')) 'Unexpected service injection'
    Assert-That ($inputConfig.services.app.environment.NEW_APP_SETTING -ceq $script:fixtureValues.NEW_APP_SETTING.Replace('$', '$$')) 'Invalid Compose escaping'
    Clear-AppRuntime
    $script:RuntimeProvider = { return @{} }
    Assert-Throws { Initialize-AppRuntime }
    foreach ($key in @('SPRING_APPLICATION_JSON', 'SERVERPORT', 'JAVA_TOOL_OPTIONS', 'JAVATOOLOPTIONS', 'APP_IMAGE', 'MYSQL_ROOT_PASSWORD', 'GOOGLEAPPLICATIONCREDENTIALS', 'FIREBASE_KEY_PATH', 'FIREBASE_KEYPATH', 'FIREBASE_CREDENTIALS_JSON',
        'STORAGE_SERVER_TO_S3_URL', 'STORAGE_SERVERTOS3URL', 'bad-name')) {
        $script:fixtureValues[$key] = 'fixture'
        $script:RuntimeProvider = { return $script:fixtureValues }
        Assert-Throws { Initialize-AppRuntime }
        $script:fixtureValues.Remove($key)
    }
    $script:fixtureValues['JWT_KEY'] = ' '
    Assert-Throws { Initialize-AppRuntime }
    $script:fixtureValues['JWT_KEY'] = 'test-JWT_KEY'
    $duplicates = [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
    foreach ($key in $script:fixtureValues.Keys) { $duplicates.Add($key, $script:fixtureValues[$key]) }
    $duplicates.Add('jwt_key', 'fixture')
    $script:duplicateFixture = $duplicates
    $script:RuntimeProvider = { return $script:duplicateFixture }
    Assert-Throws { Initialize-AppRuntime }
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
        param($Tool, [string[]]$Arguments, [string]$InputText, [string]$FirebasePath, [string]$ServerPort)
        if ($Tool -ceq 'docker') {
            $script:composeArguments = $Arguments
            $script:composeInput = $InputText
            $script:composeFirebasePath = $FirebasePath
            $script:composeServerPort = $ServerPort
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
    Assert-That ($script:composeArguments -contains '-' -and $script:composeInput -like '*NEW_APP_SETTING*') 'Missing app override'
    Assert-That ($script:composeFirebasePath -ceq 'fixture.bin' -and $script:composeServerPort -ceq '18080') 'Missing Compose inputs'
    Clear-AppRuntime

    # 인프라 검사에서 DB 식별자를 사용하고 Redis 장애를 거부하는지 확인한다.
    & {
        $network = @{ 'pikume-prod_default' = @{} }
        $fixture = @{
            dbRead = $null
            pong = 'PONG'
            containers = @{
                'prod-db' = @{
                    Id = 'a' * 64; Image = 'db-image'
                    NetworkSettings = @{ Networks = $network }
                    Mounts = @(@{ Destination = '/var/lib/mysql'; Type = 'volume'; Name = 'piku-back_piku-data' })
                }
                redis = @{
                    Id = 'b' * 64; Image = 'redis-image'
                    NetworkSettings = @{ Networks = $network }
                    Mounts = @(@{ Destination = '/data'; Type = 'volume'; Name = 'piku-back_redis-data' })
                }
                minio = @{
                    Id = 'c' * 64; Image = 'minio-image'
                    NetworkSettings = @{ Networks = $network; Ports = @{ '9000/tcp' = @(@{ HostIp = '127.0.0.1'; HostPort = '9000' }) } }
                    Mounts = @(@{ Destination = '/data'; Type = 'bind'; Source = (Join-Path $script:Root 'minio-data') })
                }
            }
        }
        function Get-ServiceContainer { param($Service) return $fixture.containers[$Service] }
        function Invoke-Tool {
            param($Tool, $Arguments)
            if ($Tool -cne 'docker' -or ($Arguments[0..1] -join ' ') -cne 'image inspect') { throw 'Unexpected tool' }
            return (@{ Id = $Arguments[2] } | ConvertTo-Json -Compress)
        }
        function Invoke-Compose {
            param($Arguments)
            if ($Arguments[0] -ceq 'config') {
                $service = $Arguments[2]
                if ($service -ceq 'prod-db') { return 'db-image' }
                return "$service-image"
            }
            if (($Arguments -join ' ') -ceq 'exec -T redis redis-cli ping') { return $fixture.pong }
            if (($Arguments -join ' ') -ceq 'exec -T prod-db getent hosts prod-db redis minio') { return 'hosts' }
            throw 'Unexpected compose command'
        }
        function Assert-AppDatabaseRead { param($DatabaseId) $fixture.dbRead = $DatabaseId }
        $identity = Assert-AppRuntime
        Assert-That ($identity -ceq ((@(('a' * 64), ('b' * 64), ('c' * 64))) -join ',')) 'Incorrect infrastructure identity'
        Assert-That ($fixture.dbRead -ceq ('a' * 64)) 'Incorrect database container'
        $fixture.dbRead = $null
        $fixture.pong = 'NOAUTH'
        $failed = $false
        try { $null = Assert-Infrastructure } catch { $failed = $_.Exception.Message -ceq 'Redis unavailable' }
        Assert-That $failed 'Redis failure was not rejected'
        Assert-Throws { Assert-AppRuntime }
        Assert-That ($null -eq $fixture.dbRead) 'Database read ran after Redis failure'
    }

    $script:steps = @()
    $script:failure = ''
    $script:changedInfrastructure = $false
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
    function Assert-AppRuntime { Record-Step 'preflight'; return 'db,redis,minio' }
    function Invoke-Compose { param($Arguments) if (($Arguments -join ' ') -cne 'pull app') { throw 'Unexpected compose command' }; Record-Step 'pull' }
    function Assert-Image { param($Manifest) Record-Step 'image' }
    function Get-AppConfigHash { param($Reference) return 'hash' }
    function Set-App { param($Manifest) Record-Step 'replace' }
    function Wait-App { param($Manifest) Record-Step 'verify' }
    function Assert-AppConfiguration { param($ExpectedHash) Record-Step 'configuration' }
    function Assert-Infrastructure {
        Record-Step 'infrastructure'
        if ($script:changedInfrastructure) { return 'other-db,redis,minio' }
        return 'db,redis,minio'
    }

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
    $script:failure = ''
    $script:latest = 'v5.0.0'
    $script:changedInfrastructure = $true
    Assert-That ((Invoke-Deployment) -eq 1) 'Changed infrastructure must fail deployment'
    $record = Get-Content (Join-Path $directory 'attempt.json') -Raw | ConvertFrom-Json
    Assert-That ($record.version -ceq '5.0.0') 'Replacement attempt was not recorded'
    $events = Get-Content (Join-Path $directory 'events.jsonl') -Raw
    Assert-That ($events -match 'Unexpected service container') 'Infrastructure change reason was not recorded'
    Assert-That ($events -notmatch 'test-PROD_DB_PASSWORD' -and $events -notmatch 'Fixture failure') 'Unsafe event output'
    'Windows deployment tests passed'
} finally {
    Clear-AppRuntime
    Remove-Item -LiteralPath $directory -Recurse -Force
}
