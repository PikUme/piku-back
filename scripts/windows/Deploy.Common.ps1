# 배포 진입점에서 불러오는 공통 검사 함수를 정의한다.
# 릴리스 이미지와 DB·Redis·MinIO 연결 및 데이터 상태를 확인한다.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$script:Repository = 'PikUme/piku-back'
$script:ImageName = 'ghcr.io/pikume/piku-back'
$script:DeployerVersion = [version]'2.0.0'
$script:HealthProbe = 'curl -fsS --max-time 5 http://127.0.0.1:${SERVER_PORT:-8080}$1 2>/dev/null || printf PROBE_FAILED'
$script:QueryPrefix = 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B --default-character-set=utf8mb4 piku_prod -e "$(printf %s '
$script:QuerySuffix = ' | base64 -d)"'

function Get-FailureReason {
    param($ErrorRecord)
    $message = $ErrorRecord.Exception.Message
    $allowed = @('docker failed', 'gh failed', 'Release is not published and immutable',
        'Release asset is not bound to a digest', 'Release asset digest mismatch',
        'Invalid or unsupported deployment manifest', 'Image binding mismatch',
        'Unexpected service container', 'Expected exactly one service container',
        'Unexpected data mount', 'Unexpected volume name', 'Unexpected bind source',
        'Unexpected infrastructure network', 'Unexpected infrastructure image', 'Redis unavailable',
        'Object read failed', 'Probe object is empty', 'Migration changes require maintenance',
        'Unexpected Flyway history', 'App image or health mismatch', 'Proxied API unavailable',
        'Proxied API response invalid', 'Deployment probe mismatch', 'App verification timed out', 'Recorded configuration changed',
        'Running configuration changed', 'Infrastructure containers changed', 'Unknown app configuration',
        'Release does not descend from deployed commit', 'Configuration changed', 'Schema fingerprint changed', 'Schema fingerprint unavailable',
        'App health status is not UP', 'App health status missing', 'Previous app verification timed out', 'App health unavailable',
        'Database query unavailable', 'App replacement failed', 'Image unavailable',
        'Runtime input unavailable', 'Runtime command failed', 'Runtime target invalid',
        'Runtime revision changed', 'Runtime not ready', 'Runtime check failed')
    if ($message -eq 'App verification timed out' -and $ErrorRecord.Exception.Data.Contains('LastReason')) {
        $last = $ErrorRecord.Exception.Data['LastReason']
        if ($last -in $allowed -or $last -eq 'Operation failed') { return "$message ($last)" }
    }
    if ($message -in $allowed) { return $message }
    return 'Operation failed'
}

function Invoke-Tool {
    param([string]$Tool, [string[]]$Arguments)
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

function Invoke-Compose {
    param([string[]]$Arguments)
    $allowed = $false
    if ($Arguments.Count -eq 3 -and $Arguments[0] -ceq 'config' -and $Arguments[1] -ceq '--hash' -and $Arguments[2] -ceq 'app') { $allowed = $true }
    if ($Arguments.Count -in @(3, 4) -and $Arguments[0] -ceq 'ps' -and $Arguments[1] -ceq '-q' -and
        $Arguments[-1] -cin @('app', 'prod-db', 'redis', 'minio') -and ($Arguments.Count -eq 3 -or $Arguments[2] -ceq '-a')) { $allowed = $true }
    if ($Arguments.Count -eq 2 -and $Arguments[0] -ceq 'pull' -and $Arguments[1] -ceq 'app') { $allowed = $true }
    if (($Arguments -join ' ') -ceq 'stop -t 120 app' -or
        ($Arguments -join ' ') -ceq 'up -d --no-deps --no-build --pull never app') { $allowed = $true }
    if ($Arguments.Count -eq 8 -and ($Arguments[0..4] -join ' ') -ceq 'exec -T app sh -c' -and $Arguments[5] -ceq $script:HealthProbe -and $Arguments[6] -ceq 'sh' -and
        $Arguments[7] -cin @('/actuator/health', '/actuator/health/readiness')) { $allowed = $true }
    $queryPattern = '^' + [regex]::Escape($script:QueryPrefix) + '[A-Za-z0-9+/]+={0,2}' + [regex]::Escape($script:QuerySuffix) + '$'
    if ($Arguments.Count -eq 6 -and ($Arguments[0..4] -join ' ') -ceq 'exec -T prod-db sh -c' -and
        $Arguments[5] -cmatch $queryPattern) { $allowed = $true }
    if (($Arguments -join ' ') -ceq 'exec -T prod-db getent hosts prod-db redis minio' -or
        ($Arguments -join ' ') -ceq 'exec -T redis redis-cli ping') { $allowed = $true }
    if (-not $allowed) { throw 'Compose operation denied' }
    $prefix = @('compose', '--project-name', 'pikume-prod', '--project-directory', $script:Root,
        '--env-file', (Join-Path $PSScriptRoot 'compose-variables.txt'), '-f', (Join-Path $script:Root 'docker-compose.prod.yml'))
    $temporary = @()
    try {
        foreach ($name in @('MYSQL_ROOT_PASSWORD', 'MINIO_ROOT_USER', 'MINIO_ROOT_PASSWORD')) {
            if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) {
                [Environment]::SetEnvironmentVariable($name, [guid]::NewGuid().ToString('N'), 'Process')
                $temporary += $name
            }
        }
        Invoke-Tool docker ($prefix + $Arguments)
    } finally {
        foreach ($name in $temporary) { [Environment]::SetEnvironmentVariable($name, $null, 'Process') }
    }
}

function Get-ReleaseManifest {
    param([string]$Tag)
    if ($Tag -cnotmatch '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$') { throw 'Invalid release tag' }
    $release = (Invoke-Tool gh @('api', "repos/$script:Repository/releases/tags/$Tag")) | ConvertFrom-Json -AsHashtable
    if ($release.draft -or $release.prerelease -or -not $release.immutable -or $release.tag_name -cne $Tag -or -not $release.published_at) {
        throw 'Release is not published and immutable'
    }
    $assets = @($release.assets | Where-Object { $_.name -ceq 'deployment.json' })
    if ($assets.Count -ne 1 -or $assets[0].state -ne 'uploaded' -or $assets[0].digest -notmatch '^sha256:[a-f0-9]{64}$') {
        throw 'Release asset is not bound to a digest'
    }
    $ref = (Invoke-Tool gh @('api', "repos/$script:Repository/git/ref/tags/$Tag")) | ConvertFrom-Json -AsHashtable
    $object = $ref.object
    for ($i = 0; $object.type -eq 'tag' -and $i -lt 8; $i++) {
        $object = ((Invoke-Tool gh @('api', "repos/$script:Repository/git/tags/$($object.sha)")) | ConvertFrom-Json -AsHashtable).object
    }
    if ($object.type -ne 'commit' -or $object.sha -notmatch '^[a-f0-9]{40}$') { throw 'Invalid tag target' }
    $dir = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
    [void][IO.Directory]::CreateDirectory($dir)
    try {
        $null = Invoke-Tool gh @('release', 'download', $Tag, '--repo', $script:Repository, '--pattern', 'deployment.json', '--dir', $dir)
        $file = Join-Path $dir 'deployment.json'
        $hash = 'sha256:' + (Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($hash -cne $assets[0].digest) { throw 'Release asset digest mismatch' }
        $manifest = Get-Content -LiteralPath $file -Raw | ConvertFrom-Json -AsHashtable
    } finally { Remove-Item -LiteralPath $dir -Recurse -Force }
    if ($manifest.schemaVersion -ne 1 -or $manifest.version -cne $Tag.Substring(1) -or
        $manifest.image -cne $script:ImageName -or $manifest.digest -notmatch '^sha256:[a-f0-9]{64}$' -or
        $manifest.commit -cne $object.sha -or $manifest.minimumDeployerVersion -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$' -or
        $manifest.minimumDeployerVersion -cne $script:DeployerVersion.ToString() -or
        $manifest.deploymentMode -notin @('AUTO', 'MAINTENANCE') -or $manifest.migrations -isnot [array]) {
        throw 'Invalid or unsupported deployment manifest'
    }
    $seen = @{}
    foreach ($migration in $manifest.migrations) {
        if ($migration.version -notmatch '^[0-9]+(\.[0-9]+)*$' -or $seen.ContainsKey([string]$migration.version) -or
            ($migration.checksum -isnot [long] -and $migration.checksum -isnot [int]) -or $migration.checksum -lt [int]::MinValue -or $migration.checksum -gt [int]::MaxValue) {
            throw 'Invalid migration metadata'
        }
        $seen[[string]$migration.version] = $true
    }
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
    param([string]$Service, [switch]$IncludeStopped)
    $options = @('ps', '-q')
    if ($IncludeStopped) { $options += '-a' }
    $id = (Invoke-Compose ($options + $Service)).Trim()
    if ($id -notmatch '^[a-f0-9]{12,64}$') { throw 'Expected exactly one service container' }
    $container = @((Invoke-Tool docker @('container', 'inspect', $id)) | ConvertFrom-Json -AsHashtable)[0]
    if (-not $container.Config.Labels -or (-not $IncludeStopped -and -not $container.State.Running) -or $container.Config.Labels['com.docker.compose.project'] -cne 'pikume-prod' -or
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

function Assert-App {
    param($Manifest, [switch]$Proxied)
    $null = Confirm-AppRuntime $Manifest $script:ExpectedRuntimeRevision
    $imageId = Assert-Image $Manifest
    $app = Get-ServiceContainer 'app'
    if ($app.Image -cne $imageId) { throw 'Image binding mismatch' }
    if (-not $app.State.ContainsKey('Health') -or -not $app.State.Health -or -not $app.State.Health.ContainsKey('Status')) {
        throw 'App health status missing'
    }
    if ($app.State.Health.Status -ne 'healthy') { throw 'App image or health mismatch' }
    $probe = $script:HealthProbe
    foreach ($path in @('/actuator/health', '/actuator/health/readiness')) {
        $body = Invoke-Compose @('exec', '-T', 'app', 'sh', '-c', $probe, 'sh', $path)
        if ($body -ceq 'PROBE_FAILED') { throw 'App health unavailable' }
        try { $health = $body | ConvertFrom-Json -AsHashtable } catch { throw 'App health unavailable' }
        if (-not $health -or $health.status -cne 'UP') { throw 'App health status is not UP' }
    }
    if ($Proxied) {
        $target = Get-TrustedAppTarget $Manifest
        $nonce = [guid]::NewGuid().ToString('N')
        $port = if ([string]::IsNullOrEmpty($env:SERVER_PORT)) { '8080' } else { $env:SERVER_PORT }
        if ($port -cnotmatch '^[0-9]{1,5}$' -or [int]$port -lt 1 -or [int]$port -gt 65535) { throw 'Deployment probe mismatch' }
        $path = '/api/characters/fixed?deploymentProbe=' + $nonce
        Assert-SameRuntimeTarget $Manifest $target
        try {
            $localHeaders = Invoke-Tool docker @('exec', $target.Id, 'curl', '-q', '--silent', '--show-error', '--fail',
                '--max-time', '15', '--max-redirs', '0', '--no-location', '--noproxy', '*', '--http1.1',
                '--dump-header', '-', '--output', '/dev/null', "http://127.0.0.1:$port$path")
        } catch { throw 'Deployment probe mismatch' }
        $statuses = [regex]::Matches($localHeaders, '(?m)^HTTP/[^\s]+[ \t]+([^\r\n]+)\r?$')
        $headers = [regex]::Matches($localHeaders, '(?im)^X-Deployment-Probe:[^\r\n]*')
        if ($statuses.Count -ne 1 -or $statuses[0].Groups[1].Value -notmatch '^200(?:[ \t]|$)' -or $headers.Count -ne 1) {
            throw 'Deployment probe mismatch'
        }
        $probeMatch = [regex]::Match($headers[0].Value, '^(?i:X-Deployment-Probe):[ \t]*([a-f0-9]{64})[ \t]*$')
        if (-not $probeMatch.Success) { throw 'Deployment probe mismatch' }
        $localProbe = $probeMatch.Groups[1].Value
        $uri = 'https://api.pikume.com' + $path
        try { $response = Invoke-WebRequest -Uri $uri -Headers @{ 'Cache-Control' = 'no-cache' } -TimeoutSec 15 -MaximumRedirection 0 }
        catch { throw 'Proxied API unavailable' }
        if ($response.StatusCode -ne 200 -or $response.Headers['Content-Type'] -notmatch '^application/json(?:;|$)') { throw 'Proxied API unavailable' }
        $characters = $response.Content | ConvertFrom-Json -NoEnumerate
        if ($characters -isnot [array]) { throw 'Proxied API response invalid' }
        $proxyHeaders = @($response.Headers['X-Deployment-Probe'])
        if ($proxyHeaders.Count -ne 1 -or $proxyHeaders[0] -cnotmatch '^[a-f0-9]{64}$' -or $proxyHeaders[0] -cne $localProbe) {
            throw 'Deployment probe mismatch'
        }
        Assert-SameRuntimeTarget $Manifest $target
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

function Invoke-DatabaseQuery {
    param([string]$Query)
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Query))
    $command = $script:QueryPrefix + $encoded + $script:QuerySuffix
    try { Invoke-Compose @('exec', '-T', 'prod-db', 'sh', '-c', $command) }
    catch { throw 'Database query unavailable' }
}

function Assert-Migrations {
    param($Manifest, [switch]$VerifiedBaseline)
    $rows = Invoke-DatabaseQuery 'SELECT version, type, checksum, success FROM flyway_schema_history ORDER BY installed_rank'
    $actual = @{}
    foreach ($line in $rows.Split([char]10)) {
        $parts = $line.Trim().Split([char]9)
        if ($parts.Count -ne 4 -or $parts[0] -notmatch '^[0-9]+(\.[0-9]+)*$' -or
            $parts[3] -ne '1' -or $actual.ContainsKey($parts[0])) { throw 'Unexpected Flyway history' }
        if ($parts[1] -ceq 'BASELINE' -and $parts[0] -ceq '1' -and $parts[2] -ceq 'NULL' -and $VerifiedBaseline) {
            $actual[$parts[0]] = $null
        } elseif ($parts[1] -ceq 'SQL' -and $parts[2] -match '^-?[0-9]+$') {
            $actual[$parts[0]] = [int]$parts[2]
        } else { throw 'Unexpected Flyway history' }
    }
    if ($actual.Count -ne $Manifest.migrations.Count) { throw 'Migration changes require maintenance' }
    foreach ($migration in $Manifest.migrations) {
        $version = [string]$migration.version
        if (-not $actual.ContainsKey($version) -or
            ($null -ne $actual[$version] -and $actual[$version] -ne $migration.checksum) -or
            ($null -eq $actual[$version] -and (-not $VerifiedBaseline -or $version -cne '1'))) {
            throw 'Migration changes require maintenance'
        }
    }
}

function Get-SchemaHash {
    $query = @"
SET SESSION time_zone = '+00:00';
SET NAMES utf8mb4 COLLATE utf8mb4_bin;
SELECT kind, payload FROM (
 SELECT 'table' AS kind, HEX(JSON_ARRAY(TABLE_NAME,TABLE_TYPE,ENGINE,TABLE_COLLATION,CREATE_OPTIONS)) AS payload FROM information_schema.TABLES WHERE TABLE_SCHEMA='piku_prod'
 UNION ALL SELECT 'column', HEX(JSON_ARRAY(TABLE_NAME,ORDINAL_POSITION,COLUMN_NAME,COLUMN_TYPE,IS_NULLABLE,COLUMN_DEFAULT,EXTRA,CHARACTER_SET_NAME,COLLATION_NAME,GENERATION_EXPRESSION)) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='piku_prod'
 UNION ALL SELECT 'index', HEX(JSON_ARRAY(TABLE_NAME,INDEX_NAME,NON_UNIQUE,SEQ_IN_INDEX,COLUMN_NAME,EXPRESSION,COLLATION,SUB_PART,INDEX_TYPE,IS_VISIBLE)) FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='piku_prod'
 UNION ALL SELECT 'constraint', HEX(JSON_ARRAY(TABLE_NAME,CONSTRAINT_NAME,CONSTRAINT_TYPE,ENFORCED)) FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA='piku_prod'
 UNION ALL SELECT 'key', HEX(JSON_ARRAY(TABLE_NAME,CONSTRAINT_NAME,ORDINAL_POSITION,COLUMN_NAME,POSITION_IN_UNIQUE_CONSTRAINT,REFERENCED_TABLE_SCHEMA,REFERENCED_TABLE_NAME,REFERENCED_COLUMN_NAME)) FROM information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA='piku_prod'
 UNION ALL SELECT 'foreign', HEX(JSON_ARRAY(TABLE_NAME,CONSTRAINT_NAME,UNIQUE_CONSTRAINT_SCHEMA,UNIQUE_CONSTRAINT_NAME,MATCH_OPTION,UPDATE_RULE,DELETE_RULE)) FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA='piku_prod'
 UNION ALL SELECT 'check', HEX(JSON_ARRAY(tc.TABLE_NAME,cc.CONSTRAINT_NAME,cc.CHECK_CLAUSE)) FROM information_schema.CHECK_CONSTRAINTS cc JOIN information_schema.TABLE_CONSTRAINTS tc ON tc.CONSTRAINT_SCHEMA=cc.CONSTRAINT_SCHEMA AND tc.CONSTRAINT_NAME=cc.CONSTRAINT_NAME WHERE cc.CONSTRAINT_SCHEMA='piku_prod' AND tc.CONSTRAINT_TYPE='CHECK'
) AS schema_rows ORDER BY kind, payload
"@
    $rows = Invoke-DatabaseQuery $query
    $lines = $rows.Split([char]10)
    if ($lines.Count -lt 2) { throw 'Schema fingerprint unavailable' }
    foreach ($line in $lines) {
        if ($line.Trim() -notmatch '^(table|column|index|constraint|key|foreign|check)\t[0-9A-F]+$') { throw 'Schema fingerprint unavailable' }
    }
    return Get-Sha256 ($rows.Trim() -replace [char]13, '')
}

function Assert-Schema {
    param([string]$Expected)
    if ($Expected -notmatch '^[a-f0-9]{64}$' -or (Get-SchemaHash) -cne $Expected) { throw 'Schema fingerprint changed' }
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

function Get-Sha256 {
    param([string]$Text)
    [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($Text))).ToLowerInvariant()
}

function Get-Hmac {
    param([byte[]]$Key, [string]$Text)
    $hmac = [Security.Cryptography.HMACSHA256]::new($Key)
    try { return ,$hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($Text)) } finally { $hmac.Dispose() }
}

function Assert-ObjectRead {
    param([hashtable]$Values)
    if (-not $env:MINIO_PROBE_KEY -or -not $env:STORAGE_BUCKET -or -not $Values.STORAGE_ACCESS_KEY -or -not $Values.STORAGE_SECRET_KEY) {
        throw 'Object probe configuration missing'
    }
    if ($env:MINIO_PROBE_KEY.Split('/') -contains '..' -or $env:MINIO_PROBE_KEY.Split('/') -contains '.') { throw 'Invalid object key' }
    $bucket = [uri]::EscapeDataString($env:STORAGE_BUCKET)
    $key = (($env:MINIO_PROBE_KEY.Split('/') | ForEach-Object { [uri]::EscapeDataString($_) }) -join '/')
    $path = "/$bucket/$key"
    $now = [DateTime]::UtcNow
    $date = $now.ToString('yyyyMMdd')
    $stamp = $now.ToString('yyyyMMddTHHmmssZ')
    $empty = Get-Sha256 ''
    $headers = "host:127.0.0.1:9000" + [char]10 + "x-amz-content-sha256:$empty" + [char]10 + "x-amz-date:$stamp" + [char]10
    $signed = 'host;x-amz-content-sha256;x-amz-date'
    $canonical = @('GET', $path, '', $headers, $signed, $empty) -join [char]10
    $scope = "$date/us-east-1/s3/aws4_request"
    $toSign = @('AWS4-HMAC-SHA256', $stamp, $scope, (Get-Sha256 $canonical)) -join [char]10
    $signingKey = [Text.Encoding]::UTF8.GetBytes('AWS4' + $Values.STORAGE_SECRET_KEY)
    foreach ($part in @($date, 'us-east-1', 's3', 'aws4_request')) { $signingKey = Get-Hmac $signingKey $part }
    $signature = [Convert]::ToHexString((Get-Hmac $signingKey $toSign)).ToLowerInvariant()
    $auth = "AWS4-HMAC-SHA256 Credential=$($Values.STORAGE_ACCESS_KEY)/$scope, SignedHeaders=$signed, Signature=$signature"
    $client = [Net.Http.HttpClient]::new()
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get, "http://127.0.0.1:9000$path")
    $timeout = [Threading.CancellationTokenSource]::new([TimeSpan]::FromSeconds(15))
    try {
        $client.Timeout = [Threading.Timeout]::InfiniteTimeSpan
        [void]$request.Headers.TryAddWithoutValidation('Authorization', $auth)
        [void]$request.Headers.TryAddWithoutValidation('x-amz-content-sha256', $empty)
        [void]$request.Headers.TryAddWithoutValidation('x-amz-date', $stamp)
        $request.Headers.Range = [Net.Http.Headers.RangeHeaderValue]::new(0, 0)
        try { $response = $client.Send($request, [Net.Http.HttpCompletionOption]::ResponseHeadersRead, $timeout.Token) }
        catch { throw 'Object read failed' }
        try {
            if ([int]$response.StatusCode -notin @(200, 206)) { throw 'Object read failed' }
            try {
                $stream = $response.Content.ReadAsStream($timeout.Token)
                try {
                    $buffer = [byte[]]::new(1)
                    $read = $stream.ReadAsync($buffer, 0, 1, $timeout.Token).GetAwaiter().GetResult()
                    if ($read -ne 1) { throw 'Probe object is empty' }
                } finally { $stream.Dispose() }
            } catch { throw 'Object read failed' }
        } finally { $response.Dispose() }
    } finally { $timeout.Dispose(); $request.Dispose(); $client.Dispose() }
}

function Assert-Infrastructure {
    $db = Get-ServiceContainer 'prod-db'
    $redis = Get-ServiceContainer 'redis'
    $minio = Get-ServiceContainer 'minio'
    foreach ($container in @($db, $redis, $minio)) {
        $networks = @($container.NetworkSettings.Networks.Keys)
        if ($networks.Count -ne 1 -or $networks[0] -cne 'pikume-prod_default') { throw 'Unexpected infrastructure network' }
    }
    foreach ($pair in @(@($db, $env:MYSQL_IMAGE), @($redis, $env:REDIS_IMAGE), @($minio, $env:MINIO_IMAGE))) {
        $expected = @((Invoke-Tool docker @('image', 'inspect', $pair[1])) | ConvertFrom-Json -AsHashtable)[0]
        if ($pair[0].Image -cne $expected.Id) { throw 'Unexpected infrastructure image' }
    }
    Assert-Mount $db '/var/lib/mysql' 'volume' $env:MYSQL_VOLUME_NAME
    Assert-Mount $redis '/data' 'volume' $env:REDIS_VOLUME_NAME
    Assert-Mount $minio '/data' 'bind' $env:MINIO_DATA_DIR
    $null = Invoke-Compose @('exec', '-T', 'prod-db', 'getent', 'hosts', 'prod-db', 'redis', 'minio')
    $pong = Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'ping')
    if ($pong.Trim() -cne 'PONG') { throw 'Redis unavailable' }
}

function Write-State {
    param($State)
    $temp = Join-Path $script:StateDirectory ([guid]::NewGuid().ToString() + '.tmp')
    try {
        [IO.File]::WriteAllText($temp, ($State | ConvertTo-Json -Depth 20), [Text.UTF8Encoding]::new($false))
        [IO.File]::Move($temp, (Join-Path $script:StateDirectory 'state.json'), $true)
    } finally { if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force } }
}

function Wait-App {
    param($Manifest, [int]$TimeoutSeconds = 360)
    $until = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    $lastReason = 'Operation failed'
    do {
        try { Assert-App $Manifest -Proxied; return }
        catch {
            $lastReason = Get-FailureReason $_
            if ($lastReason -in @('Runtime input unavailable', 'Runtime revision changed', 'Runtime target invalid', 'Runtime command failed')) { throw }
        }
        if ([DateTime]::UtcNow -ge $until) { break }
        Start-Sleep -Seconds 5
    } while ([DateTime]::UtcNow -lt $until)
    $failure = [TimeoutException]::new('App verification timed out')
    $failure.Data['LastReason'] = $lastReason
    throw $failure
}

function Set-App {
    param($Manifest)
    $inputValues = Get-RuntimeInput
    if ($inputValues.Revision -cne $script:ExpectedRuntimeRevision) { throw 'Runtime revision changed' }
    $env:APP_IMAGE = Get-ImageReference $Manifest
    try { $null = Invoke-Compose @('up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'app') }
    catch { throw 'App replacement failed' }
}

function Assert-ReplacementTarget {
    param($Previous, $Target, [string]$PreviousHash)
    if ((Get-AppConfigHash (Get-ImageReference $Previous)) -cne $PreviousHash) { throw 'Recorded configuration changed' }
    $app = Get-ServiceContainer 'app' -IncludeStopped
    $previousId = Assert-Image $Previous
    $targetId = Assert-Image $Target
    $targetHash = Get-AppConfigHash (Get-ImageReference $Target)
    $hash = $app.Config.Labels['com.docker.compose.config-hash']
    if (($app.Image -cne $previousId -or $hash -cne $PreviousHash) -and
        ($app.Image -cne $targetId -or $hash -cne $targetHash)) { throw 'Unknown app configuration' }
}

function Get-LatestTag {
    param([string]$Current, [string[]]$Quarantined)
    $pages = (Invoke-Tool gh @('api', '--paginate', '--slurp', "repos/$script:Repository/releases?per_page=100")) | ConvertFrom-Json -AsHashtable -NoEnumerate
    $best = [version]$Current
    $tag = $null
    foreach ($page in $pages) {
        foreach ($release in $page) {
            $candidate = [string]$release.tag_name
            if ($release.draft -or $release.prerelease -or @($release.assets | Where-Object { $_.name -ceq 'deployment.json' }).Count -ne 1 -or $candidate -cnotmatch '^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$' -or $candidate -in $Quarantined) { continue }
            try { $version = [version]$candidate.Substring(1) } catch { continue }
            if ($version -gt $best) { $best = $version; $tag = $candidate }
        }
    }
    return $tag
}


function Get-InfraIdentity {
    $ids = foreach ($service in @('prod-db', 'redis', 'minio')) { (Get-ServiceContainer $service).Id }
    return ($ids -join ',')
}

function Assert-InfraIdentity {
    param([string]$Expected)
    Assert-Infrastructure
    if ((Get-InfraIdentity) -cne $Expected) { throw 'Infrastructure containers changed' }
}

function Wait-PendingReady {
    param($Previous, $Target, [switch]$Expired, [long]$GraceUntil)
    $until = [DateTime]::UtcNow.AddSeconds(60)
    do {
        $app = Get-ServiceContainer 'app' -IncludeStopped
        if (-not $app.State.Running) { return 'stopped' }
        if (-not $app.State.ContainsKey('Health') -or -not $app.State.Health -or -not $app.State.Health.ContainsKey('Status')) {
            throw 'App health status missing'
        }
        $status = $app.State.Health.Status
        if ($Previous -and $Target) {
            $isTarget = $app.Image -ceq (Assert-Image $Target)
            if (-not $isTarget -and $app.Image -cne (Assert-Image $Previous)) { throw 'Unknown app configuration' }
            $manifest = if ($isTarget) { $Target } else { $Previous }
            if ($Expired -and $status -ne 'healthy') {
                if ([DateTimeOffset]::UtcNow.ToUnixTimeSeconds() -ge $GraceUntil) {
                    if (-not $isTarget) { throw 'Previous app verification timed out' }
                    return $status
                }
                $null = Confirm-AppRuntime $manifest $script:ExpectedRuntimeRevision
                return 'restarting'
            }
            $delivered = $false
            $null = Confirm-AppRuntime $manifest $script:ExpectedRuntimeRevision -Delivered ([ref]$delivered)
            if ($delivered) {
                Assert-SameRuntimeTarget $manifest @{ Id = $app.Id; StartedAt = $app.State.StartedAt }
                $after = Get-ServiceContainer 'app' -IncludeStopped
                if ($after.Id -cne $app.Id -or $after.Image -cne $app.Image -or
                    $after.State.StartedAt -cne $app.State.StartedAt -or -not $after.State.Running) { throw 'Runtime target invalid' }
                if (-not $after.State.ContainsKey('Health') -or -not $after.State.Health -or
                    -not $after.State.Health.ContainsKey('Status')) { throw 'App health status missing' }
                $status = $after.State.Health.Status
                if ($status -ne 'healthy') { return 'restarting' }
            }
        }
        if ($status -ne 'starting') { return $status }
        if ([DateTime]::UtcNow -ge $until) { return 'starting' }
        Start-Sleep -Seconds 5
    } while ($true)
}

function Assert-SameMigrations {
    param($Previous, $Target)
    $checksums = @{}
    foreach ($migration in $Previous.migrations) { $checksums[[string]$migration.version] = $migration.checksum }
    if ($checksums.Count -ne $Target.migrations.Count) { throw 'Migration changes require maintenance' }
    foreach ($migration in $Target.migrations) {
        $version = [string]$migration.version
        if (-not $checksums.ContainsKey($version) -or $checksums[$version] -ne $migration.checksum) {
            throw 'Migration changes require maintenance'
        }
    }
}
