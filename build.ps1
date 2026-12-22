[CmdletBinding()]
param(
    [switch]$Build,
    [switch]$Status,
    [switch]$Download,
    [switch]$Logs
)

$ErrorActionPreference = 'Stop'
$selected = @($Build, $Status, $Download, $Logs | Where-Object { $_ }).Count
if ($selected -gt 1) { throw 'Choose only one action.' }
Set-Location -LiteralPath $PSScriptRoot
$stateFile = Join-Path $PSScriptRoot '.build-state.json'

function Invoke-Git {
    param([string[]]$Arguments)
    $previous = $ErrorActionPreference
    try {
        $ErrorActionPreference = 'Continue'
        $output = @(& git @Arguments 2>&1 | ForEach-Object { $_.ToString() })
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $previous }
    if ($code -ne 0) { throw ("Git failed: " + ($output -join ' ')) }
    return @($output | Where-Object { $_ -notmatch '^warning: ' })
}

function Get-ApiToken {
    if ($env:GH_TOKEN) { return $env:GH_TOKEN }
    if ($env:GITHUB_TOKEN) { return $env:GITHUB_TOKEN }
    if (Get-Command gh -ErrorAction SilentlyContinue) {
        try {
            $token = (& gh auth token 2>$null | Out-String).Trim()
            if ($LASTEXITCODE -eq 0 -and $token) { return $token }
        } catch { }
    }
    # Ask the existing Git credential helper for an already cached login.
    $oldInteractive = $env:GCM_INTERACTIVE
    $oldPrompt = $env:GIT_TERMINAL_PROMPT
    try {
        $env:GCM_INTERACTIVE = 'Never'
        $env:GIT_TERMINAL_PROMPT = '0'
        $query = 'protocol=https' + [char]10 + 'host=github.com' + [char]10 + [char]10
        $lines = @($query | & git credential fill 2>$null)
        if ($LASTEXITCODE -eq 0) {
            $password = $lines | Where-Object { $_ -like 'password=*' } | Select-Object -First 1
            if ($password) { return $password.Substring(9) }
        }
    } catch { } finally {
        $env:GCM_INTERACTIVE = $oldInteractive
        $env:GIT_TERMINAL_PROMPT = $oldPrompt
    }
    return $null
}

function Invoke-GitHub {
    param([string]$Path, [string]$Method = 'GET', $Body = $null)
    $headers = @{
        'User-Agent' = 'Android-Workflows-PowerShell'
        'Accept' = 'application/vnd.github+json'
        'X-GitHub-Api-Version' = '2022-11-28'
    }
    if ($script:token) { $headers.Authorization = 'Bearer ' + $script:token }
    $parameters = @{
        Uri = 'https://api.github.com' + $Path
        Method = $Method
        Headers = $headers
        ErrorAction = 'Stop'
        TimeoutSec = 30
    }
    if ($null -ne $Body) {
        $parameters.ContentType = 'application/json'
        $parameters.Body = $Body | ConvertTo-Json -Compress
    }
    Invoke-RestMethod @parameters
}

function Save-GitHubZip {
    param([string]$Path, [string]$Destination)
    if (-not $script:token) { throw 'GitHub login required. Set GH_TOKEN or sign in with gh or Git Credential Manager.' }
    # GitHub returns a short lived download URL. Send credentials only to GitHub.
    $request = [System.Net.HttpWebRequest]::Create('https://api.github.com' + $Path)
    $request.AllowAutoRedirect = $false
    $request.UserAgent = 'Android-Workflows-PowerShell'
    $request.Headers['Authorization'] = 'Bearer ' + $script:token
    $request.Timeout = 30000
    $response = $request.GetResponse()
    try { $location = $response.Headers['Location'] } finally { $response.Close() }
    if (-not $location -or -not $location.StartsWith('https://')) { throw 'GitHub did not return a download URL.' }
    Invoke-WebRequest -Uri $location -OutFile $Destination -UseBasicParsing -TimeoutSec 120
}

function Save-State {
    param([string]$Sha, $RunId)
    @{ sha = $Sha; runId = $RunId } | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
}

function Find-Run {
    param([string]$Sha, [string]$Event = '', [string]$Correlation = '')
    $path = "$script:repoPath/actions/workflows/build-apk.yml/runs?head_sha=$Sha&per_page=100"
    if ($Event) { $path += "&event=$Event" }
    $result = Invoke-GitHub $path
    $result.workflow_runs | Where-Object {
        $_.head_sha -eq $Sha -and (-not $Correlation -or $_.display_title -eq ("APK " + $Correlation))
    } | Select-Object -First 1
}

function Get-RecordedRun {
    $sha = (Invoke-Git -Arguments @('rev-parse', 'HEAD') | Select-Object -First 1).Trim()
    if (Test-Path -LiteralPath $stateFile) {
        $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
        if ($state.sha -eq $sha -and $state.runId) {
            $run = Invoke-GitHub "$script:repoPath/actions/runs/$($state.runId)"
            if ($run.head_sha -eq $sha) { return $run }
        }
    }
    $run = Find-Run $sha
    if (-not $run) { throw 'No build found for the current commit. Run .\build.ps1 first.' }
    Save-State $sha $run.id
    return $run
}

function Save-Logs {
    param($Run)
    $dir = Join-Path $PSScriptRoot 'logs'
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $zip = Join-Path $dir ("run-" + $Run.id + ".zip")
    Save-GitHubZip "$script:repoPath/actions/runs/$($Run.id)/logs" $zip
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $archive = [System.IO.Compression.ZipFile]::OpenRead($zip)
    $log = Join-Path $dir 'build.log'
    $writer = [System.IO.StreamWriter]::new($log, $false, [System.Text.Encoding]::UTF8)
    try {
        foreach ($entry in $archive.Entries) {
            if (-not $entry.FullName.EndsWith('.txt')) { continue }
            $reader = [System.IO.StreamReader]::new($entry.Open())
            try { $writer.WriteLine($reader.ReadToEnd()) } finally { $reader.Dispose() }
        }
    } finally { $writer.Dispose(); $archive.Dispose() }
    $errors = @(Get-Content -LiteralPath $log | Where-Object {
        $_ -match '(^e: |^error:|^> Task .* FAILED|^FAILURE:|^\* What went wrong:|^> .+|^Caused by:|##\[error\]|command not found)'
    } | Select-Object -Last 8)
    if ($errors.Count) { Write-Output ('[ERROR] ' + (($errors | ForEach-Object { $_.Trim() }) -join ' | ')) }
    Write-Output '[LOG] logs/build.log'
}

function Download-Apk {
    param($Run)
    if ($Run.status -ne 'completed' -or $Run.conclusion -ne 'success') {
        throw "Build is not successful: $($Run.status) / $($Run.conclusion)."
    }
    $items = Invoke-GitHub "$script:repoPath/actions/runs/$($Run.id)/artifacts?per_page=100"
    $artifact = $items.artifacts | Where-Object { $_.name -eq 'Android-Test-APK' -and -not $_.expired } | Select-Object -First 1
    if (-not $artifact) { throw 'APK artifact is missing or expired.' }
    $dir = Join-Path $PSScriptRoot ("dist/" + $Run.id)
    New-Item -ItemType Directory -Force -Path $dir | Out-Null
    $zip = Join-Path $dir 'Android-Test-APK.zip'
    Save-GitHubZip "$script:repoPath/actions/artifacts/$($artifact.id)/zip" $zip
    $extract = Join-Path $dir ([Guid]::NewGuid().ToString('N'))
    Expand-Archive -LiteralPath $zip -DestinationPath $extract
    $apks = @(Get-ChildItem -LiteralPath $extract -Filter '*.apk' -File -Recurse)
    if (-not $apks.Count) { throw 'No APK found in artifact.' }
    foreach ($apk in $apks) {
        Write-Output ("[APK] " + $apk.FullName)
        Write-Output ('[SIZE] {0:N1} MB' -f ($apk.Length / 1MB))
        Write-Output ('[SHA256] ' + (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash)
    }
    Write-Output ("[DOWNLOAD] https://github.com/$script:repoName/actions/runs/$($Run.id)/artifacts/$($artifact.id)")
    Write-Output ("[RUN] " + $Run.html_url)
}

try {
    if (-not (Get-Command git -ErrorAction SilentlyContinue)) { throw 'Git is required.' }
    $null = Invoke-Git -Arguments @('rev-parse', '--show-toplevel')
    $remote = (Invoke-Git -Arguments @('remote', 'get-url', 'origin') | Select-Object -First 1).Trim()
    if ($remote -notmatch '^(?:https://github\.com/|git@github\.com:|ssh://git@github\.com/)([^/]+/[^/]+?)(?:\.git)?/?$') {
        throw 'origin must point to a GitHub repository.'
    }
    $script:repoName = $Matches[1]
    $script:repoPath = '/repos/' + $script:repoName
    $script:token = Get-ApiToken

    if ($Status -or $Download -or $Logs) {
        $run = Get-RecordedRun
        if ($Status) {
            Write-Output ("[BUILD] " + $run.status + ' ' + $run.conclusion)
            Write-Output ("[RUN] " + $run.html_url)
        } elseif ($Download) { Download-Apk $run } else { Save-Logs $run }
        exit 0
    }

    if (-not $script:token) {
        throw 'GitHub login required before committing. Sign in with Git Credential Manager, gh, or set GH_TOKEN.'
    }
    $repository = Invoke-GitHub $script:repoPath
    if ($repository.permissions -and -not $repository.permissions.push) {
        throw 'The signed in account does not have repository write access.'
    }
    $branch = (Invoke-Git -Arguments @('branch', '--show-current') | Select-Object -First 1).Trim()
    if (-not $branch) { throw 'A named branch is required.' }
    $staged = @(Invoke-Git -Arguments @('diff', '--cached', '--name-only'))
    if ($staged.Count) { throw 'Staged changes already exist. Review and commit them before running this script.' }
    $deleted = @(Invoke-Git -Arguments @('diff', '--name-only', '--diff-filter=D'))
    if ($deleted.Count) { throw 'Tracked files were deleted. Review those changes before building.' }
    $paths = @('app', 'gradle', 'tools', '.github/workflows/build-apk.yml', '.gitignore',
        'build.gradle.kts', 'settings.gradle.kts', 'gradle.properties', 'gradlew',
        'gradlew.bat', 'build.ps1', 'README.md', 'AGENTS.md') |
        Where-Object { Test-Path -LiteralPath $_ }
    if ($paths.Count) { $null = Invoke-Git -Arguments (@('add', '--') + @($paths)) }
    if (Test-Path -LiteralPath 'gradlew') {
        $null = Invoke-Git -Arguments @('update-index', '--chmod=+x', '--', 'gradlew')
    }
    $staged = @(Invoke-Git -Arguments @('diff', '--cached', '--name-only'))
    if ($staged.Count) {
        $blocked = @($staged | Where-Object {
            $_ -match '(^|/)(\.env(?:\..*)?|local\.properties|.*\.(?:jks|keystore|pem|key|p12))$|credentials.*\.json$|service-account.*\.json$'
        })
        if ($blocked.Count) { throw 'A credential or local file is staged. Review the index before continuing.' }
        $null = Invoke-Git -Arguments @('diff', '--cached', '--check')
        Invoke-Git -Arguments @('diff', '--cached', '--stat') | Write-Output
        $identity = @()
        $hasName = $true
        $hasEmail = $true
        try { $null = Invoke-Git -Arguments @('config', '--get', 'user.name') } catch { $hasName = $false }
        try { $null = Invoke-Git -Arguments @('config', '--get', 'user.email') } catch { $hasEmail = $false }
        if (-not $hasName -or -not $hasEmail) {
            if (-not $script:token) { throw 'Configure Git user.name and user.email or sign in to GitHub before committing.' }
            $user = Invoke-GitHub '/user'
            if (-not $hasName) { $identity += @('-c', ('user.name=' + $user.login)) }
            if (-not $hasEmail) { $identity += @('-c', ('user.email=' + $user.id + '+' + $user.login + '@users.noreply.github.com')) }
        }
        $null = Invoke-Git -Arguments ($identity + @('commit', '-m', 'Update Android project'))
    }
    $sha = (Invoke-Git -Arguments @('rev-parse', 'HEAD') | Select-Object -First 1).Trim()
    $previousRemote = ''
    try { $previousRemote = (Invoke-Git -Arguments @('rev-parse', "refs/remotes/origin/$branch") | Select-Object -First 1).Trim() } catch { }
    Write-Output '[BUILD] Pushing code'
    $null = Invoke-Git -Arguments @('push', '-u', 'origin', $branch)
    if (-not $script:token) { $script:token = Get-ApiToken }
    if (-not $script:token) { throw 'Push finished. GitHub API login required: use GH_TOKEN, gh auth login, or Git Credential Manager.' }
    Save-State $sha $null
    $run = $null
    if ($previousRemote -ne $sha) {
        Write-Output '[BUILD] Waiting for push workflow'
        for ($i = 0; $i -lt 12 -and -not $run; $i++) {
            try { $run = Find-Run $sha 'push' } catch {
                if ($i -eq 11) { throw }
            }
            if (-not $run) { Start-Sleep -Seconds 10 }
        }
        if (-not $run) { throw 'Push workflow not found yet. Use -Status to resume.' }
    } elseif (-not $Build) {
        try { $run = Find-Run $sha } catch { }
    }
    if (-not $run) {
        $id = [Guid]::NewGuid().ToString('N')
        Write-Output '[BUILD] Starting workflow'
        $null = Invoke-GitHub "$script:repoPath/actions/workflows/build-apk.yml/dispatches" 'POST' @{ ref = $branch; inputs = @{ build_id = $id } }
        for ($i = 0; $i -lt 12 -and -not $run; $i++) {
            Start-Sleep -Seconds 10
            $run = Find-Run $sha 'workflow_dispatch' $id
        }
        if (-not $run) { throw 'Dispatched run not found for this commit. Check the branch and workflow on GitHub.' }
    }
    Save-State $sha $run.id
    Write-Output ("[RUN] " + $run.html_url)
    if ($Build) { exit 0 }
    $deadline = (Get-Date).AddMinutes(35)
    while ($run.status -ne 'completed') {
        if ((Get-Date) -ge $deadline) { throw 'Wait timed out. Use -Status or -Download to resume.' }
        Write-Output '[BUILD] Running'
        Start-Sleep -Seconds 20
        $run = Invoke-GitHub "$script:repoPath/actions/runs/$($run.id)"
    }
    if ($run.conclusion -ne 'success') {
        Write-Output '[BUILD] FAILED'
        try { Save-Logs $run } catch { Write-Output '[LOG] Could not download logs; check the run.' }
        exit 1
    }
    Write-Output '[BUILD] Success'
    Download-Apk $run
} catch {
    Write-Output ('[ERROR] ' + $_.Exception.Message)
    exit 1
}
