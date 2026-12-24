# 배포 진입점에서 불러오는 공통 검사 함수를 정의한다.
# 릴리스 이미지와 DB·Redis·MinIO 연결 및 데이터 상태를 확인한다.

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$script:Repository = 'PikUme/piku-back'
$script:ImageName = 'ghcr.io/pikume/piku-back'
$script:DeployerVersion = [version]'2.0.0'
$script:AppKeys = @('PROD_DB_USERNAME', 'PROD_DB_PASSWORD', 'STORAGE_ACCESS_KEY', 'STORAGE_SECRET_KEY',
    'JWT_KEY', 'ADMIN_OTP_ENCRYPTION_KEY', 'DISCORD_WEBHOOK_URL', 'OUTBOUNDEMAIL_APIKEY')
$script:AppRuntimeValues = $null
$script:AppRuntimeOriginal = $null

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
        'Proxied API response invalid', 'App verification timed out', 'Recorded configuration changed',
        'Running configuration changed', 'Infrastructure containers changed', 'Unknown app configuration',
        'Release does not descend from deployed commit', 'Configuration changed', 'Schema fingerprint changed', 'Schema fingerprint unavailable',
        'App health status is not UP', 'App health status missing', 'Previous app verification timed out', 'App health unavailable',
        'Database query unavailable', 'App replacement failed', 'Image unavailable',
        'App runtime unavailable', 'Firebase path missing', 'App database read failed', 'Compose operation denied',
        'Migration runner unavailable', 'Migration already running', 'Migration result unknown', 'Invalid migration sequence',
        'Previous app container changed', 'Previous app restart failed', 'Flyway history changed')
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

function Assert-FirebasePath {
    if ([string]::IsNullOrWhiteSpace($env:FIREBASE_CREDENTIALS_PATH) -or
        -not [IO.Path]::IsPathFullyQualified($env:FIREBASE_CREDENTIALS_PATH) -or
        -not (Test-Path -LiteralPath $env:FIREBASE_CREDENTIALS_PATH -PathType Leaf)) { throw 'Firebase path missing' }
}

function Initialize-AppRuntime {
    Assert-FirebasePath
    if ($null -ne $script:AppRuntimeValues) { return }
    $keys = @($script:AppKeys) + @('GEMINI_API_KEY')
    $provider = Get-Variable -Name RuntimeProvider -Scope Script -ErrorAction SilentlyContinue
    if ($provider -and $provider.Value) {
        try { $values = & $provider.Value } catch { throw 'App runtime unavailable' }
        if ($values -isnot [System.Collections.IDictionary]) { throw 'App runtime unavailable' }
        foreach ($key in $values.Keys) {
            if ($key -cnotin $keys) { throw 'App runtime unavailable' }
        }
    } else {
        $values = @{}
        foreach ($key in $keys) { $values[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
    }
    foreach ($key in $script:AppKeys) {
        if ($values[$key] -isnot [string] -or [string]::IsNullOrWhiteSpace($values[$key])) { throw 'App runtime unavailable' }
    }
    if ($null -ne $values['GEMINI_API_KEY'] -and $values['GEMINI_API_KEY'] -isnot [string]) { throw 'App runtime unavailable' }
    $original = @{}
    foreach ($key in $keys) { $original[$key] = [Environment]::GetEnvironmentVariable($key, 'Process') }
    $script:AppRuntimeOriginal = $original
    try {
        foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $values[$key], 'Process') }
        $script:AppRuntimeValues = $values
    } catch {
        Clear-AppRuntime
        throw 'App runtime unavailable'
    }
}

function Clear-AppRuntime {
    if ($null -ne $script:AppRuntimeOriginal) {
        foreach ($key in $script:AppRuntimeOriginal.Keys) {
            [Environment]::SetEnvironmentVariable($key, $script:AppRuntimeOriginal[$key], 'Process')
        }
    }
    $script:AppRuntimeOriginal = $null
    $script:AppRuntimeValues = $null
}

function Invoke-Compose {
    param([string[]]$Arguments)
    $command = $Arguments -join ' '
    $allowed = $command -ceq 'config --hash app' -or $command -ceq 'pull app' -or
        $command -ceq 'stop -t 120 app' -or $command -ceq 'up -d --no-deps --no-build --pull never app'
    if ($Arguments.Count -in @(3, 4) -and $Arguments[0] -ceq 'ps' -and $Arguments[1] -ceq '-q' -and
        $Arguments[-1] -cin @('app', 'prod-db', 'redis', 'minio') -and ($Arguments.Count -eq 3 -or $Arguments[2] -ceq '-a')) { $allowed = $true }
    if ($Arguments.Count -eq 8 -and ($Arguments[0..4] -join ' ') -ceq 'exec -T app sh -c' -and
        $Arguments[5] -ceq 'curl -fsS --max-time 5 http://127.0.0.1:$' + '{SERVER_PORT:-8080}$1 2>/dev/null || printf PROBE_FAILED' -and
        $Arguments[6] -ceq 'sh' -and $Arguments[7] -cin @('/actuator/health', '/actuator/health/readiness')) { $allowed = $true }
    $queryPattern = '^' + [regex]::Escape('MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B --default-character-set=utf8mb4 piku_prod -e "$(printf %s ') +
        '[A-Za-z0-9+/]+={0,2}' + [regex]::Escape(' | base64 -d)"')
    if ($Arguments.Count -eq 6 -and ($Arguments[0..4] -join ' ') -ceq 'exec -T prod-db sh -c' -and $Arguments[5] -cmatch $queryPattern) { $allowed = $true }
    if ($command -ceq 'exec -T prod-db getent hosts prod-db redis minio' -or
        $command -ceq 'exec -T redis redis-cli ping') { $allowed = $true }
    if (-not $allowed) { throw 'Compose operation denied' }
    if ($command -in @('pull app', 'stop -t 120 app', 'up -d --no-deps --no-build --pull never app') -and
        $null -eq $script:AppRuntimeValues) { throw 'App runtime unavailable' }
    if ($command -in @('stop -t 120 app', 'up -d --no-deps --no-build --pull never app')) { Assert-FirebasePath }
    $prefix = @('compose', '--project-name', 'pikume-prod', '--project-directory', $script:Root,
        '--env-file', (Join-Path $PSScriptRoot 'compose-variables.txt'), '-f', (Join-Path $script:Root 'docker-compose.prod.yml'))
    $temporary = @()
    try {
        $defaults = @{}
        foreach ($key in $script:AppKeys) { $defaults[$key] = 'unused-compose-readonly' }
        $defaults['FIREBASE_CREDENTIALS_PATH'] = '/unused-compose-readonly/firebase.json'
        foreach ($key in @('MYSQL_ROOT_PASSWORD', 'MINIO_ROOT_USER', 'MINIO_ROOT_PASSWORD')) { $defaults[$key] = 'unused-compose-readonly' }
        foreach ($name in $defaults.Keys) {
            if ([string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name, 'Process'))) {
                [Environment]::SetEnvironmentVariable($name, $defaults[$name], 'Process')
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
        [version]$manifest.minimumDeployerVersion -gt $script:DeployerVersion -or
        $manifest.deploymentMode -notin @('AUTO', 'MAINTENANCE') -or $manifest.migrations -isnot [array]) {
        throw 'Invalid or unsupported deployment manifest'
    }
    $seen = @{}
    foreach ($migration in $manifest.migrations) {
        if ($migration.version -notmatch '^[0-9]+(\.[0-9]+)*$' -or $seen.ContainsKey([string]$migration.version) -or
            ($migration.checksum -isnot [long] -and $migration.checksum -isnot [int]) -or $migration.checksum -lt [int]::MinValue -or $migration.checksum -gt [int]::MaxValue) {
            throw 'Invalid migration metadata'
        }
        if ([version]$manifest.minimumDeployerVersion -ge [version]'2.0.0' -or $migration.Contains('script')) { Assert-MigrationScript $migration }
        if ([version]$manifest.minimumDeployerVersion -ge [version]'2.0.0' -or $migration.Contains('sha256')) { Assert-MigrationFingerprint $migration }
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
    $imageId = Assert-Image $Manifest
    $app = Get-ServiceContainer 'app'
    $networks = @($app.NetworkSettings.Networks.Keys)
    if ($networks.Count -ne 1 -or $networks[0] -cne 'pikume-prod_default') { throw 'Unexpected infrastructure network' }
    if ($app.Image -cne $imageId) { throw 'Image binding mismatch' }
    if (-not $app.State.ContainsKey('Health') -or -not $app.State.Health -or -not $app.State.Health.ContainsKey('Status')) {
        throw 'App health status missing'
    }
    if ($app.State.Health.Status -ne 'healthy') { throw 'App image or health mismatch' }
    $probe = 'curl -fsS --max-time 5 http://127.0.0.1:${SERVER_PORT:-8080}$1 2>/dev/null || printf PROBE_FAILED'
    foreach ($path in @('/actuator/health', '/actuator/health/readiness')) {
        $body = Invoke-Compose @('exec', '-T', 'app', 'sh', '-c', $probe, 'sh', $path)
        if ($body -ceq 'PROBE_FAILED') { throw 'App health unavailable' }
        try { $health = $body | ConvertFrom-Json -AsHashtable } catch { throw 'App health unavailable' }
        if (-not $health -or $health.status -cne 'UP') { throw 'App health status is not UP' }
    }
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

function Invoke-DatabaseQuery {
    param([string]$Query)
    $encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($Query))
    $command = 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -N -B --default-character-set=utf8mb4 piku_prod -e "$(printf %s ' + $encoded + ' | base64 -d)"'
    try { Invoke-Compose @('exec', '-T', 'prod-db', 'sh', '-c', $command) }
    catch { throw 'Database query unavailable' }
}

function Assert-MigrationScript {
    param($Migration)
    if (-not $Migration.Contains('script') -or $Migration['script'] -isnot [string] -or
        $Migration['script'] -cnotmatch '^(?:[^/\\\r\n\t]+/)*V[0-9]+(?:[._][0-9]+)*__[^/\\\r\n\t]+\.sql$' -or
        @($Migration['script'].Split('/') | Where-Object { $_ -in @('.', '..') }).Count -gt 0) {
        throw 'Invalid migration sequence'
    }
}

function Assert-MigrationFingerprint {
    param($Migration)
    if (-not $Migration.Contains('sha256') -or $Migration['sha256'] -isnot [string] -or
        $Migration['sha256'] -cnotmatch '^[a-f0-9]{64}$') { throw 'Invalid migration sequence' }
}

function Assert-Migrations {
    param($Manifest, [switch]$VerifiedBaseline, $Candidate, [string]$ExpectedHistoryHash, [string]$PrefixHistoryHash,
        [int]$PrefixCount, [switch]$ReturnHistoryHash)
    $rows = Invoke-DatabaseQuery 'SELECT version, type, checksum, success, script FROM flyway_schema_history ORDER BY installed_rank'
    $lines = @($rows.Split([char]10) | ForEach-Object { $_.TrimEnd([char]13) })
    $actual = @{}
    $scripts = @{}
    foreach ($line in $lines) {
        $parts = $line.Trim().Split([char]9)
        if ($parts.Count -ne 5 -or $parts[0] -notmatch '^[0-9]+(\.[0-9]+)*$' -or
            $parts[3] -ne '1' -or $actual.ContainsKey($parts[0])) { throw 'Unexpected Flyway history' }
        if ($parts[1] -ceq 'BASELINE' -and $parts[0] -ceq '1' -and $parts[2] -ceq 'NULL' -and $VerifiedBaseline) {
            $actual[$parts[0]] = $null
        } elseif ($parts[1] -ceq 'SQL' -and $parts[2] -match '^-?[0-9]+$' -and $parts[4]) {
            $actual[$parts[0]] = [int]$parts[2]
            $scripts[$parts[0]] = $parts[4]
        } else { throw 'Unexpected Flyway history' }
    }
    if ($actual.Count -ne $Manifest.migrations.Count) { throw 'Migration changes require maintenance' }
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i].Split([char]9)[0] -cne [string]$Manifest.migrations[$i].version) { throw 'Flyway history changed' }
    }
    $historyHash = Get-Sha256 ($lines -join [char]10)
    if ($ExpectedHistoryHash -and $historyHash -cne $ExpectedHistoryHash) { throw 'Flyway history changed' }
    if ($PrefixHistoryHash) {
        if ($PrefixCount -lt 1 -or $PrefixCount -gt $lines.Count -or
            (Get-Sha256 ($lines[0..($PrefixCount - 1)] -join [char]10)) -cne $PrefixHistoryHash) { throw 'Flyway history changed' }
    }
    $candidateScripts = @{}
    if ($Candidate) {
        foreach ($migration in $Candidate.migrations) {
            Assert-MigrationScript $migration
            $candidateScripts[[string]$migration.version] = $migration.script
        }
    }
    foreach ($migration in $Manifest.migrations) {
        $version = [string]$migration.version
        if (-not $actual.ContainsKey($version) -or
            ($null -ne $actual[$version] -and $actual[$version] -ne $migration.checksum) -or
            ($null -eq $actual[$version] -and (-not $VerifiedBaseline -or $version -cne '1'))) {
            throw 'Migration changes require maintenance'
        }
        if ($null -ne $actual[$version]) {
            if (($migration.Contains('script') -and $scripts[$version] -cne $migration.script) -or
                ($Candidate -and (-not $candidateScripts.ContainsKey($version) -or $scripts[$version] -cne $candidateScripts[$version]))) {
                throw 'Migration changes require maintenance'
            }
        }
    }
    if ($ReturnHistoryHash) { return $historyHash }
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

function Assert-AppDatabaseRead {
    param([string]$DatabaseId)
    if ($DatabaseId -notmatch '^[a-f0-9]{64}$') { throw 'App database read failed' }
    # MySQL 옵션은 표준 입력으로만 전달한다.
    $escape = {
        param([string]$Value)
        $Value.Replace('\', '\\').Replace('"', '\"').Replace([string][char]13, '\r').Replace([string][char]10, '\n').Replace([string][char]9, '\t')
    }
    $user = & $escape $env:PROD_DB_USERNAME
    $password = & $escape $env:PROD_DB_PASSWORD
    $options = '[client]' + [char]10 + 'user="' + $user + '"' + [char]10 + 'password="' + $password + '"' + [char]10
    try {
        $result = $options | & docker exec -i $DatabaseId mysql --defaults-file=/dev/stdin -h prod-db -N -B piku_prod -e 'SELECT COUNT(*) FROM flyway_schema_history' 2>$null
        if ($LASTEXITCODE -ne 0 -or ($result -join '').Trim() -notmatch '^[0-9]+$') { throw 'App database read failed' }
    } catch { throw 'App database read failed' }
}

function Assert-AppRuntime {
    $databaseId = Assert-Infrastructure -ReturnDatabaseId
    Initialize-AppRuntime
    Assert-AppDatabaseRead $databaseId
    Assert-ObjectRead
}

function Assert-ObjectRead {
    if (-not $env:MINIO_PROBE_KEY -or -not $env:STORAGE_BUCKET -or -not $env:STORAGE_ACCESS_KEY -or -not $env:STORAGE_SECRET_KEY) {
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
    $signingKey = [Text.Encoding]::UTF8.GetBytes('AWS4' + $env:STORAGE_SECRET_KEY)
    foreach ($part in @($date, 'us-east-1', 's3', 'aws4_request')) { $signingKey = Get-Hmac $signingKey $part }
    $signature = [Convert]::ToHexString((Get-Hmac $signingKey $toSign)).ToLowerInvariant()
    $auth = "AWS4-HMAC-SHA256 Credential=$env:STORAGE_ACCESS_KEY/$scope, SignedHeaders=$signed, Signature=$signature"
    $client = [Net.Http.HttpClient]::new()
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::Get, "http://127.0.0.1:9000$path")
    try {
        $client.Timeout = [TimeSpan]::FromSeconds(15)
        [void]$request.Headers.TryAddWithoutValidation('Authorization', $auth)
        [void]$request.Headers.TryAddWithoutValidation('x-amz-content-sha256', $empty)
        [void]$request.Headers.TryAddWithoutValidation('x-amz-date', $stamp)
        $request.Headers.Range = [Net.Http.Headers.RangeHeaderValue]::new(0, 0)
        try { $response = $client.Send($request, [Net.Http.HttpCompletionOption]::ResponseHeadersRead) }
        catch { throw 'Object read failed' }
        try {
            if ([int]$response.StatusCode -notin @(200, 206)) { throw 'Object read failed' }
            try {
                $stream = $response.Content.ReadAsStream()
                try { if ($stream.ReadByte() -lt 0) { throw 'Probe object is empty' } } finally { $stream.Dispose() }
            } catch { throw 'Object read failed' }
        } finally { $response.Dispose() }
    } finally { $request.Dispose(); $client.Dispose() }
}

function Assert-Infrastructure {
    param([switch]$ReturnDatabaseId)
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
    $bindings = @($minio.NetworkSettings.Ports['9000/tcp'])
    if ($bindings.Count -ne 1 -or -not $bindings[0] -or
        $bindings[0].HostIp -cne '127.0.0.1' -or $bindings[0].HostPort -cne '9000') { throw 'Unexpected infrastructure network' }
    $null = Invoke-Compose @('exec', '-T', 'prod-db', 'getent', 'hosts', 'prod-db', 'redis', 'minio')
    $pong = Invoke-Compose @('exec', '-T', 'redis', 'redis-cli', 'ping')
    if ($pong.Trim() -cne 'PONG') { throw 'Redis unavailable' }
    if ($ReturnDatabaseId) { return $db.Id }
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
    Initialize-AppRuntime
    $env:APP_IMAGE = Get-ImageReference $Manifest
    try { $null = Invoke-Compose @('up', '-d', '--no-deps', '--no-build', '--pull', 'never', 'app') }
    catch { throw 'App replacement failed' }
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

function Compare-MigrationVersion {
    param([string]$Left, [string]$Right)
    if ($Left -notmatch '^[0-9]+(\.[0-9]+)*$' -or $Right -notmatch '^[0-9]+(\.[0-9]+)*$') { throw 'Invalid migration sequence' }
    $a = $Left.Split('.')
    $b = $Right.Split('.')
    for ($i = 0; $i -lt [Math]::Max($a.Count, $b.Count); $i++) {
        $x = if ($i -lt $a.Count) { [Numerics.BigInteger]::Parse($a[$i]) } else { [Numerics.BigInteger]::Zero }
        $y = if ($i -lt $b.Count) { [Numerics.BigInteger]::Parse($b[$i]) } else { [Numerics.BigInteger]::Zero }
        $comparison = $x.CompareTo($y)
        if ($comparison -ne 0) { return $comparison }
    }
    return 0
}

function Test-MigrationExtension {
    param($Previous, $Target)
    $old = @($Previous.migrations)
    $new = @($Target.migrations)
    if ($old.Count -eq 0 -or $new.Count -lt $old.Count) { throw 'Invalid migration sequence' }
    for ($i = 0; $i -lt $new.Count; $i++) {
        Assert-MigrationScript $new[$i]
        Assert-MigrationFingerprint $new[$i]
        if ($i -gt 0 -and (Compare-MigrationVersion $new[$i - 1].version $new[$i].version) -ge 0) { throw 'Invalid migration sequence' }
        if ($i -lt $old.Count -and ($old[$i].version -cne $new[$i].version -or $old[$i].checksum -ne $new[$i].checksum -or
            ($old[$i].Contains('script') -and $old[$i].script -cne $new[$i].script) -or
            ($old[$i].Contains('sha256') -and $old[$i].sha256 -cne $new[$i].sha256))) {
            throw 'Invalid migration sequence'
        }
    }
    return ($new.Count -gt $old.Count)
}

function Assert-MigrationRunner {
    param($Manifest)
    if ([version]$Manifest.minimumDeployerVersion -lt [version]'2.0.0') { throw 'Migration runner unavailable' }
    $reference = Get-ImageReference $Manifest
    try { $null = Invoke-Tool docker @('run', '--rm', '--pull', 'never', '--network', 'none', '--entrypoint', '/bin/sh', $reference, '-c', 'test -x /app/migrate') }
    catch { throw 'Migration runner unavailable' }
}

function Assert-NoMigrationRunning {
    $ids = Invoke-Tool docker @('ps', '-a', '--filter', 'name=^/pikume-prod-migrate$', '--format', '{{.ID}}')
    if (-not [string]::IsNullOrWhiteSpace($ids)) { throw 'Migration already running' }
}

function Invoke-FlywayMigration {
    param($Manifest)
    Assert-NoMigrationRunning
    if ($null -eq $script:AppRuntimeValues) { throw 'App runtime unavailable' }
    $reference = Get-ImageReference $Manifest
    $PSNativeCommandUseErrorActionPreference = $false
    & docker run --rm --name pikume-prod-migrate --pull never --network pikume-prod_default `
        -e PROD_DB_USERNAME -e PROD_DB_PASSWORD -e 'PROD_DB_URL=jdbc:mysql://prod-db:3306/piku_prod' `
        --entrypoint /app/migrate $reference *> $null
    return $LASTEXITCODE
}

function Start-PreviousApp {
    param($Manifest, [string]$ContainerId, [string]$ConfigHash)
    if ($ContainerId -notmatch '^[a-f0-9]{64}$') { throw 'Previous app container changed' }
    $app = Get-ServiceContainer 'app' -IncludeStopped
    $imageId = Assert-Image $Manifest
    if ($app.Id -cne $ContainerId -or $app.Image -cne $imageId -or
        $app.Config.Labels['com.docker.compose.config-hash'] -cne $ConfigHash -or $app.State.Running) {
        throw 'Previous app container changed'
    }
    try { $null = Invoke-Tool docker @('start', $ContainerId) } catch { throw 'Previous app restart failed' }
}
