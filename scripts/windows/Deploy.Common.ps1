# 배포 진입점에서 불러오는 공통 검사 함수를 정의한다.
# 릴리스 이미지와 기존 인프라 연결을 확인한다.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$script:Repository = 'PikUme/piku-back'
$script:ImageName = 'ghcr.io/pikume/piku-back'
$script:RequiredAppKeys = @('PROD_DB_USERNAME', 'PROD_DB_PASSWORD', 'STORAGE_ACCESS_KEY', 'STORAGE_SECRET_KEY',
    'STORAGE_BUCKET', 'CLIENT_TO_S3_URL', 'JWT_KEY', 'ADMIN_OTP_ENCRYPTION_KEY', 'ADMIN_ALLOWED_ORIGINS',
    'ADMIN_SESSION_COOKIE_NAME', 'ADMIN_CSRF_COOKIE_NAME', 'ADMIN_CSRF_HEADER_NAME', 'ADMIN_CSRF_COOKIE_DOMAIN',
    'DISCORD_WEBHOOK_URL', 'OUTBOUNDEMAIL_APIKEY', 'MAIL_FROM_ADDRESS', 'FEEDBACK_RECIPIENT')
$script:AppRuntimeValues = $null
$script:AppFirebasePath = $null
$script:AppServerPort = $null


# 외부 도구의 출력과 인증정보를 배포 기록에 남기지 않는다.
function Get-FailureReason {
    param($ErrorRecord)
    $message = $ErrorRecord.Exception.Message
    $allowed = @('docker failed', 'gh failed', 'Release is not published and immutable',
        'Release asset is not bound to a digest', 'Release asset digest mismatch',
        'Invalid or unsupported deployment manifest', 'Invalid release tag', 'Invalid tag target',
        'Image binding mismatch', 'Image unavailable', 'Unexpected service container',
        'Expected exactly one service container', 'Unexpected data mount', 'Unexpected volume name',
        'Unexpected bind source', 'Unexpected infrastructure network', 'Unexpected infrastructure image',
        'Redis unavailable', 'App image or health mismatch', 'App health status missing',
        'App health status is not UP', 'App health unavailable', 'Proxied API unavailable',
        'Proxied API response invalid', 'App verification timed out', 'Running configuration changed',
        'Release does not descend from deployed commit', 'App replacement failed',
        'App runtime unavailable', 'Firebase path missing', 'App database read failed',
        'Compose operation denied', 'Initial release tag required', 'Invalid deployment record',
        'Release is not newer')
    if ($message -eq 'App verification timed out' -and $ErrorRecord.Exception.Data.Contains('LastReason')) {
        $last = $ErrorRecord.Exception.Data['LastReason']
        if ($last -in $allowed) { return "$message ($last)" }
    }
    if ($message -in $allowed) { return $message }
    return 'Operation failed'
}


function Invoke-Tool {
    param([string]$Tool, [string[]]$Arguments, [string]$InputText, [string]$FirebasePath, [string]$ServerPort)
    if ($PSBoundParameters.ContainsKey('InputText')) {
        $start = [Diagnostics.ProcessStartInfo]::new()
        $start.FileName = $Tool
        $start.UseShellExecute = $false
        $start.CreateNoWindow = $true
        $start.RedirectStandardInput = $true
        $start.RedirectStandardOutput = $true
        $start.RedirectStandardError = $true
        $start.StandardInputEncoding = [Text.UTF8Encoding]::new($false, $true)
        $start.StandardOutputEncoding = [Text.UTF8Encoding]::new($false, $true)
        $start.Environment['GOOGLE_APPLICATION_CREDENTIALS'] = $FirebasePath
        $start.Environment['SERVER_PORT'] = $ServerPort
        foreach ($argument in $Arguments) { [void]$start.ArgumentList.Add($argument) }
        $process = [Diagnostics.Process]::new()
        $process.StartInfo = $start
        try {
            if (-not $process.Start()) { throw "$Tool failed" }
            $output = $process.StandardOutput.ReadToEndAsync()
            $errors = $process.StandardError.BaseStream.CopyToAsync([IO.Stream]::Null)
            $process.StandardInput.Write($InputText)
            $process.StandardInput.Close()
            $process.WaitForExit()
            $null = $errors.GetAwaiter().GetResult()
            if ($process.ExitCode -ne 0) { throw "$Tool failed" }
            return $output.GetAwaiter().GetResult()
        } catch { throw "$Tool failed" }
        finally {
            try { if (-not $process.HasExited) { $process.Kill($true) } } catch { }
            $process.Dispose()
        }
    }
    if ($Tool -eq 'docker' -and $Arguments.Count -ge 2 -and $Arguments[0] -eq 'image' -and $Arguments[1] -eq 'inspect') {
        $streams = & $Tool @Arguments 2>&1
        if ($LASTEXITCODE -ne 0) {
            if (($streams -join [char]10) -match 'no such image') { throw 'Image unavailable' }
            throw 'docker failed'
        }
        $output = @($streams | Where-Object { $_ -isnot [System.Management.Automation.ErrorRecord] })
    } else {
        $output = & $Tool @Arguments 2>$null
        if ($LASTEXITCODE -ne 0) { throw "$Tool failed" }
    }
    return ($output -join [char]10)
}

# Firebase 파일 경로는 Compose 프로젝트 루트를 기준으로 해석한다.
function Get-FirebasePath {
    param([string]$Relative = $script:AppFirebasePath)
    if ([string]::IsNullOrWhiteSpace($Relative) -or [IO.Path]::IsPathRooted($Relative)) { throw 'Firebase path missing' }
    try { return [IO.Path]::GetFullPath((Join-Path $script:Root $Relative)) }
    catch { throw 'Firebase path missing' }
}

function Assert-FirebasePath {
    param([string]$Relative = $script:AppFirebasePath)
    if (-not (Test-Path -LiteralPath (Get-FirebasePath $Relative) -PathType Leaf)) { throw 'Firebase path missing' }
}

# 앱 설정의 이름과 필수값을 한 곳에서 검증한다.
function Initialize-AppRuntime {
    if ($null -ne $script:AppRuntimeValues) { Assert-FirebasePath; return }
    $provider = Get-Variable -Name RuntimeProvider -Scope Script -ErrorAction SilentlyContinue
    if (-not $provider -or -not $provider.Value) { throw 'App runtime unavailable' }
    try { $values = & $provider.Value } catch { throw 'App runtime unavailable' }
    if ($values -isnot [Collections.IDictionary]) { throw 'App runtime unavailable' }
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $validated = [Collections.Generic.Dictionary[string,string]]::new([StringComparer]::Ordinal)
    $firebase = $null
    $serverPort = ''
    # Spring의 환경변수 이름 변환으로 고정 설정을 덮어쓰는 별칭도 차단한다.
    $reserved = @('PROFILE', 'APPIMAGE', 'PRODDBURL', 'STORAGETYPE', 'STORAGESERVERTOS3URL',
        'FIREBASECREDENTIALSJSON', 'FIREBASEKEYPATH', 'GOOGLEAPPLICATIONCREDENTIALS',
        'SERVERPORT', 'SERVERSHUTDOWN', 'SERVERTOS3URL',
        'PATH', 'HOME', 'HOSTNAME', 'LANG', 'CLASSPATH', 'ENV', 'BASHENV', 'JAVAHOME', 'JAVAOPTIONS', 'JAVATOOLOPTIONS')
    foreach ($key in $values.Keys) {
        if ($key -isnot [string] -or $key -cnotmatch '^[A-Z][A-Z0-9_]*\z' -or -not $seen.Add($key)) { throw 'App runtime unavailable' }
        $value = $values[$key]
        if ($value -isnot [string] -or $value.Contains([char]0)) { throw 'App runtime unavailable' }
        if ($key -ceq 'GOOGLE_APPLICATION_CREDENTIALS') { $firebase = $value; continue }
        if ($key -ceq 'SERVER_PORT') {
            # MinIO가 호스트의 9000 포트를 사용한다.
            if ($value -ne '' -and ($value -cnotmatch '^[1-9][0-9]{0,4}\z' -or [int]$value -gt 65535 -or $value -eq '9000')) {
                throw 'App runtime unavailable'
            }
            $serverPort = $value
            continue
        }
        if ($key.Replace('_', '') -cin $reserved -or
            $key -cmatch '^(SPRING|MANAGEMENT|LOGGING|JAVA|JDK|JVM|MYSQL|REDIS|MINIO|COMPOSE|DOCKER|GITHUB|GH|LD|DYLD|PYTHON|BASH|LC)_|^SERVER_(ADDRESS|SSL|SERVLET|TOMCAT|HTTP2)(_|$)') {
            throw 'App runtime unavailable'
        }
        $validated.Add($key, $value)
    }
    foreach ($key in $script:RequiredAppKeys) {
        if (-not $validated.ContainsKey($key) -or [string]::IsNullOrWhiteSpace($validated[$key])) { throw 'App runtime unavailable' }
    }
    Assert-FirebasePath $firebase
    $script:AppFirebasePath = $firebase
    $script:AppServerPort = $serverPort
    $script:AppRuntimeValues = $validated
}

function Clear-AppRuntime {
    $script:AppRuntimeValues = $null
    $script:AppFirebasePath = $null
    $script:AppServerPort = $null
}

# Compose 보간에서 달러 기호가 바뀌지 않도록 앱 설정만 직렬화한다.
function Get-AppComposeInput {
    $environment = @{}
    foreach ($key in $script:AppRuntimeValues.Keys) {
        $environment[$key] = $script:AppRuntimeValues[$key].Replace('$', '$$')
    }
    return ConvertTo-Json -InputObject @{ services = @{ app = @{ environment = $environment } } } -Depth 5 -Compress
}

function Invoke-Compose {
    param([string[]]$Arguments)
    $command = $Arguments -join ' '
    $allowed = $command -cin @('config --hash app', 'config --images prod-db', 'config --images redis', 'config --images minio', 'pull app', 'up -d --no-deps --no-build --pull never app',
        'exec -T prod-db getent hosts prod-db redis minio', 'exec -T redis redis-cli ping')
    if ($Arguments.Count -eq 3 -and ($Arguments[0..1] -join ' ') -ceq 'ps -q' -and
        $Arguments[2] -cin @('app', 'prod-db', 'redis', 'minio')) { $allowed = $true }
    if ($Arguments.Count -eq 6 -and ($Arguments[0..4] -join ' ') -ceq 'exec -T app sh -c' -and
        $Arguments[5] -ceq 'curl -fsS --max-time 5 http://127.0.0.1:${SERVER_PORT:-8080}/actuator/health 2>/dev/null || printf PROBE_FAILED') { $allowed = $true }
    if (-not $allowed) { throw 'Compose operation denied' }
    if ($null -eq $script:AppRuntimeValues) {
        throw 'App runtime unavailable'
    }
    if ($command -ceq 'up -d --no-deps --no-build --pull never app') { Assert-FirebasePath }
    $prefix = @('compose', '--project-name', 'pikume-prod', '--project-directory', $script:Root,
        '--env-file', (Join-Path $PSScriptRoot 'compose-variables.txt'), '-f', (Join-Path $script:Root 'docker-compose.prod.yml'))
    $temporary = @()
    try {
        # 읽기 전용 Compose 평가에만 필요한 인프라 관리자 자리표시자다.
        foreach ($name in @('MINIO_ROOT_USER', 'MINIO_ROOT_PASSWORD')) {
            if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) {
                [Environment]::SetEnvironmentVariable($name, 'unused-compose-readonly', 'Process')
                $temporary += $name
            }
        }
        $inputText = Get-AppComposeInput
        Invoke-Tool docker ($prefix + @('-f', '-') + $Arguments) -InputText $inputText -FirebasePath $script:AppFirebasePath -ServerPort $script:AppServerPort
    } finally {
        foreach ($name in $temporary) { [Environment]::SetEnvironmentVariable($name, $null, 'Process') }
    }
}

# 정식 릴리스의 태그, 커밋, 명세와 이미지 참조를 대조한다.

function Get-ReleaseManifest {
    param([string]$Tag)
    if ($Tag -cnotmatch '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') { throw 'Invalid release tag' }
    try { $null = [version]$Tag.Substring(1) } catch { throw 'Invalid release tag' }
    $release = (Invoke-Tool gh @('api', "repos/$script:Repository/releases/tags/$Tag")) | ConvertFrom-Json -AsHashtable
    if ($release.draft -or $release.prerelease -or -not $release.immutable -or $release.tag_name -cne $Tag -or -not $release.published_at) {
        throw 'Release is not published and immutable'
    }
    $assets = @($release.assets | Where-Object { $_.name -ceq 'deployment.json' })
    if ($assets.Count -ne 1 -or $assets[0].state -ne 'uploaded' -or $assets[0].digest -notmatch '^sha256:[a-f0-9]{64}$') {
        throw 'Release asset is not bound to a digest'
    }
    $object = ((Invoke-Tool gh @('api', "repos/$script:Repository/git/ref/tags/$Tag")) | ConvertFrom-Json -AsHashtable).object
    for ($i = 0; $object.type -eq 'tag' -and $i -lt 8; $i++) {
        $object = ((Invoke-Tool gh @('api', "repos/$script:Repository/git/tags/$($object.sha)")) | ConvertFrom-Json -AsHashtable).object
    }
    if ($object.type -ne 'commit' -or $object.sha -cnotmatch '^[a-f0-9]{40}$') { throw 'Invalid tag target' }
    $dir = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
    [void][IO.Directory]::CreateDirectory($dir)
    try {
        $null = Invoke-Tool gh @('release', 'download', $Tag, '--repo', $script:Repository, '--pattern', 'deployment.json', '--dir', $dir)
        $file = Join-Path $dir 'deployment.json'
        $hash = 'sha256:' + (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($hash -cne $assets[0].digest) { throw 'Release asset digest mismatch' }
        $manifest = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json -AsHashtable -NoEnumerate
    } finally { Remove-Item -LiteralPath $dir -Recurse -Force }
    $keys = @('schemaVersion', 'version', 'image', 'commit', 'digest')
    if ($manifest -isnot [Collections.IDictionary] -or $manifest.Count -ne $keys.Count -or
        @($manifest.Keys | Where-Object { $_ -cnotin $keys }).Count -ne 0 -or
        ($manifest.schemaVersion -isnot [int] -and $manifest.schemaVersion -isnot [long]) -or
        $manifest.schemaVersion -ne 2 -or $manifest.version -isnot [string] -or
        $manifest.image -isnot [string] -or $manifest.commit -isnot [string] -or $manifest.digest -isnot [string] -or
        $manifest.version -cne $Tag.Substring(1) -or $manifest.image -cne $script:ImageName -or
        $manifest.digest -cnotmatch '^sha256:[a-f0-9]{64}$' -or
        $manifest.commit -cne $object.sha) { throw 'Invalid or unsupported deployment manifest' }
    return $manifest
}

function Get-ImageReference {
    param($Manifest)
    "$script:ImageName@$($Manifest.digest)"
}

function Assert-Image {
    param($Manifest)
    $reference = Get-ImageReference $Manifest
    try { $image = @((Invoke-Tool docker @('image', 'inspect', $reference)) | ConvertFrom-Json -AsHashtable)[0] }
    catch {
        if ($_.Exception.Message -eq 'Image unavailable') { throw 'Image unavailable' }
        throw 'docker failed'
    }
    if (-not $image.Config.Labels -or $image.RepoDigests -cnotcontains $reference -or
        $image.Config.Labels['org.opencontainers.image.revision'] -cne $Manifest.commit -or
        $image.Config.Labels['org.opencontainers.image.version'] -cne $Manifest.version) { throw 'Image binding mismatch' }
    return $image.Id
}

function Get-ServiceContainer {
    param([string]$Service)
    $id = (Invoke-Compose @('ps', '-q', $Service)).Trim()
    if ($id -notmatch '^[a-f0-9]{12,64}$') { throw 'Expected exactly one service container' }
    $container = @((Invoke-Tool docker @('container', 'inspect', $id)) | ConvertFrom-Json -AsHashtable)[0]
    if (-not $container.Config.Labels -or -not $container.State.Running -or $container.Config.Labels['com.docker.compose.project'] -cne 'pikume-prod' -or
        $container.Config.Labels['com.docker.compose.service'] -cne $Service) { throw 'Unexpected service container' }
    return $container
}

function Get-AppConfigHash {
    param([string]$Reference)
    $env:APP_IMAGE = $Reference
    $hash = (Invoke-Compose @('config', '--hash', 'app')).Trim()
    if ($hash -notmatch '^app\s+([a-f0-9]{64})$') { throw 'Cannot determine app configuration hash' }
    return $Matches[1]
}

# 상태 응답은 객체의 문자열 status가 UP일 때만 정상으로 판정한다.
function Assert-AppHealthResponse {
    param([string]$Body)
    try { $health = ConvertFrom-Json -InputObject $Body -AsHashtable -NoEnumerate }
    catch { throw 'App health unavailable' }
    if ($health -isnot [Collections.IDictionary]) { throw 'App health unavailable' }
    if ($health.status -isnot [string] -or $health.status -cne 'UP') { throw 'App health status is not UP' }
}

function Assert-App {
    param($Manifest, [switch]$Proxied)
    $imageId = Assert-Image $Manifest
    $app = Get-ServiceContainer 'app'
    $networks = @($app.NetworkSettings.Networks.Keys)
    if ($networks.Count -ne 1 -or $networks[0] -cne 'pikume-prod_default') { throw 'Unexpected infrastructure network' }
    if ($app.Image -cne $imageId) { throw 'Image binding mismatch' }
    if (-not $app.State.ContainsKey('Health') -or -not $app.State.Health -or -not $app.State.Health.ContainsKey('Status')) {
        throw 'App health status missing'
    }
    if ($app.State.Health.Status -ne 'healthy') { throw 'App image or health mismatch' }
    $probe = 'curl -fsS --max-time 5 http://127.0.0.1:${SERVER_PORT:-8080}/actuator/health 2>/dev/null || printf PROBE_FAILED'
    $body = Invoke-Compose @('exec', '-T', 'app', 'sh', '-c', $probe)
    if ($body -ceq 'PROBE_FAILED') { throw 'App health unavailable' }
    Assert-AppHealthResponse $body

    if ($Proxied) {
        $uri = 'https://api.pikume.com/api/characters/fixed?deploymentProbe=' + [guid]::NewGuid().ToString('N')
        try { $response = Invoke-WebRequest -Uri $uri -Headers @{ 'Cache-Control' = 'no-cache' } -TimeoutSec 15 -MaximumRedirection 0 }
        catch { throw 'Proxied API unavailable' }
        if ($response.StatusCode -ne 200 -or $response.Headers['Content-Type'] -notmatch '^application/json(?:;|$)') { throw 'Proxied API unavailable' }
        $characters = $response.Content | ConvertFrom-Json -NoEnumerate
        if ($characters -isnot [array]) { throw 'Proxied API response invalid' }
    }
}

function Assert-Ancestry {
    param([string]$Previous, [string]$Next)
    if ($Previous -notmatch '^[a-f0-9]{40}$' -or $Next -notmatch '^[a-f0-9]{40}$') { throw 'Invalid commit' }
    $comparison = (Invoke-Tool gh @('api', "repos/$script:Repository/compare/$Previous...$Next")) | ConvertFrom-Json -AsHashtable
    if ($comparison.status -notin @('ahead', 'identical') -or $comparison.merge_base_commit.sha -cne $Previous) {
        throw 'Release does not descend from deployed commit'
    }
}

function Convert-BindPath {
    param([string]$Path)
    $path = $Path.Replace('\', '/').TrimEnd('/')
    $path = $path -replace '^/(run/desktop/mnt/host|host_mnt)/', '/'
    if ($path -match '^([A-Za-z]):/(.*)$') { $path = '/' + $Matches[1] + '/' + $Matches[2] }
    return $path.ToLowerInvariant()
}

function Assert-Mount {
    param($Container, [string]$Destination, [string]$Type, [string]$Source)
    $mount = @($Container.Mounts | Where-Object { $_.Destination -ceq $Destination })
    if ($mount.Count -ne 1 -or $mount[0].Type -ne $Type) { throw 'Unexpected data mount' }
    if ($Type -eq 'volume') {
        if ($mount[0].Name -cne $Source) { throw 'Unexpected volume name' }
    } elseif ((Convert-BindPath $mount[0].Source) -cne (Convert-BindPath $Source)) {
        throw 'Unexpected bind source'
    }
}


# 앱 계정으로 대상 DB에 접속할 수 있는지 읽기 전용 질의로 확인한다.
function Assert-AppDatabaseRead {
    param([string]$DatabaseId)
    if ($DatabaseId -notmatch '^[a-f0-9]{64}$') { throw 'App database read failed' }
    $escape = {
        param([string]$Value)
        $Value.Replace('\', '\\').Replace('"', '\"').Replace([string][char]13, '\r').Replace([string][char]10, '\n').Replace([string][char]9, '\t')
    }
    $user = & $escape $script:AppRuntimeValues['PROD_DB_USERNAME']
    $password = & $escape $script:AppRuntimeValues['PROD_DB_PASSWORD']
    $options = '[client]' + [char]10 + 'user="' + $user + '"' + [char]10 + 'password="' + $password + '"' + [char]10
    try {
        $result = $options | & docker exec -i $DatabaseId mysql --defaults-file=/dev/stdin -h prod-db -N -B piku_prod -e 'SELECT 1' 2>$null
        if ($LASTEXITCODE -ne 0 -or ($result -join '').Trim() -cne '1') { throw 'App database read failed' }
    } catch { throw 'App database read failed' }
}

# 앱 교체 전에 인프라와 앱 전용 인증을 확인한다.
function Assert-AppRuntime {
    $infrastructure = Assert-Infrastructure
    Assert-AppDatabaseRead ($infrastructure.Split(',')[0])
    return $infrastructure
}

function Assert-Infrastructure {
    $db = Get-ServiceContainer 'prod-db'
    $redis = Get-ServiceContainer 'redis'
    $minio = Get-ServiceContainer 'minio'
    foreach ($container in @($db, $redis, $minio)) {
        $networks = @($container.NetworkSettings.Networks.Keys)
        if ($networks.Count -ne 1 -or $networks[0] -cne 'pikume-prod_default') { throw 'Unexpected infrastructure network' }
    }
    foreach ($pair in @(@($db, 'prod-db'), @($redis, 'redis'), @($minio, 'minio'))) {
        $image = (Invoke-Compose @('config', '--images', $pair[1])).Trim()
        if ($image -cnotmatch '^[a-zA-Z0-9][a-zA-Z0-9._/:@-]*\z') { throw 'Unexpected infrastructure image' }
        $expected = @((Invoke-Tool docker @('image', 'inspect', $image)) | ConvertFrom-Json -AsHashtable)[0]
        if ($pair[0].Image -cne $expected.Id) { throw 'Unexpected infrastructure image' }
    }
    Assert-Mount $db '/var/lib/mysql' 'volume' 'piku-back_piku-data'
    Assert-Mount $redis '/data' 'volume' 'piku-back_redis-data'
    Assert-Mount $minio '/data' 'bind' (Join-Path $script:Root 'minio-data')
    $bindings = @($minio.NetworkSettings.Ports['9000/tcp'])
    if ($bindings.Count -ne 1 -or -not $bindings[0] -or
        $bindings[0].HostIp -cne '127.0.0.1' -or $bindings[0].HostPort -cne '9000') { throw 'Unexpected infrastructure network' }
    $null = Invoke-Compose @('exec', '-T', 'prod-db', 'getent', 'hosts', 'prod-db', 'redis', 'minio')
    $pong = Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'ping')
    if ($pong.Trim() -cne 'PONG') { throw 'Redis unavailable' }
    return (@($db.Id, $redis.Id, $minio.Id) -join ',')
}

function Wait-App {
    param($Manifest, [int]$TimeoutSeconds = 360)
    $until = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    $lastReason = 'Operation failed'
    do {
        try { Assert-App $Manifest -Proxied; return }
        catch { $lastReason = Get-FailureReason $_ }
        if ([DateTime]::UtcNow -ge $until) { break }
        Start-Sleep -Seconds 5
    } while ([DateTime]::UtcNow -lt $until)
    $failure = [TimeoutException]::new('App verification timed out')
    $failure.Data['LastReason'] = $lastReason
    throw $failure
}

function Set-App {
    param($Manifest)
    $env:APP_IMAGE = Get-ImageReference $Manifest
    try { $null = Invoke-Compose @('up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'app') }
    catch { throw 'App replacement failed' }
}

function Get-LatestTag {
    param([string]$Current)
    $pages = (Invoke-Tool gh @('api', '--paginate', '--slurp', "repos/$script:Repository/releases?per_page=100")) | ConvertFrom-Json -AsHashtable -NoEnumerate
    $best = [version]$Current
    $tag = $null
    foreach ($page in $pages) {
        foreach ($release in $page) {
            $candidate = [string]$release.tag_name
            if ($release.draft -or $release.prerelease -or -not $release.immutable -or @($release.assets | Where-Object { $_.name -ceq 'deployment.json' }).Count -ne 1 -or $candidate -cnotmatch '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') { continue }
            try { $version = [version]$candidate.Substring(1) } catch { continue }
            if ($version -gt $best) { $best = $version; $tag = $candidate }
        }
    }
    return $tag
}

# 실행된 앱이 검증한 이미지와 Compose 설정을 사용하는지 확인한다.
function Assert-AppConfiguration {
    param([string]$ExpectedHash)
    $app = Get-ServiceContainer 'app'
    if ($app.Config.Labels['com.docker.compose.config-hash'] -cne $ExpectedHash) { throw 'Running configuration changed' }
    Assert-Mount $app '/app/firebase-credentials.json' 'bind' (Get-FirebasePath)
    $mount = @($app.Mounts | Where-Object { $_.Destination -ceq '/app/firebase-credentials.json' })
    if ($mount[0].RW) { throw 'Unexpected data mount' }
    $actual = @{}
    foreach ($entry in $app.Config.Env) {
        $pair = $entry.Split('=', 2)
        if ($pair.Count -eq 2) { $actual[$pair[0]] = $pair[1] }
    }
    foreach ($key in $script:AppRuntimeValues.Keys) {
        if (-not $actual.ContainsKey($key) -or $actual[$key] -cne $script:AppRuntimeValues[$key]) {
            throw 'Running configuration changed'
        }
    }
    if ($actual.ContainsKey('MYSQL_ROOT_PASSWORD') -or $actual.ContainsKey('MINIO_ROOT_PASSWORD')) { throw 'Running configuration changed' }
}
