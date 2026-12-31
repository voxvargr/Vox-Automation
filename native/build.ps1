param([switch]$TestOnly, [switch]$SkipTests)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$taskTools = Join-Path $repo '.tools'
$goRoot = Join-Path $taskTools 'go1.27.4/go'
$goExe = Join-Path $goRoot 'bin/go.exe'
New-Item -ItemType Directory -Force -Path $taskTools | Out-Null
if (-not (Test-Path -LiteralPath $goExe)) {
    $archive = Join-Path $taskTools 'go1.27.4.windows-amd64.zip'
    if (-not (Test-Path -LiteralPath $archive)) { Invoke-WebRequest 'https://go.dev/dl/go1.27.4.windows-amd64.zip' -OutFile $archive }
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne '178ab98950ac69ab25069307dc6ade79f3816e414cce95b4da166a115cde1e7e') { throw 'Pinned Go archive checksum mismatch' }
    Expand-Archive -LiteralPath $archive -DestinationPath (Join-Path $taskTools 'go1.27.4') -Force
}
$env:GOROOT = $goRoot
$env:PATH = "$(Join-Path $goRoot 'bin');$env:PATH"
$env:GOTOOLCHAIN = 'local'
$env:GOPATH = Join-Path $taskTools 'gopath'
$env:GOMODCACHE = Join-Path $taskTools 'gomod'
$env:GOCACHE = Join-Path $taskTools 'gocache'
$env:GOBIN = Join-Path $taskTools 'bin'
$env:PATH = "$env:GOBIN;$env:PATH"
New-Item -ItemType Directory -Force -Path $env:GOBIN,(Join-Path $PSScriptRoot 'build') | Out-Null
if ((& $goExe version) -notmatch 'go1\.27\.4 windows/amd64') { throw 'Wrong Go toolchain' }
Push-Location $PSScriptRoot
try {
    $metadata = & $goExe mod download -json tailscale.com@v1.106.7 | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $metadata.Error) { throw "Pinned Tailscale download failed: $($metadata.Error)" }
    & python (Join-Path $PSScriptRoot 'prepare_upstream.py') $metadata.Dir $metadata.Version $metadata.Sum
    if ($LASTEXITCODE -ne 0) { throw 'Pinned upstream source preparation failed' }
    foreach ($patchFile in @('feature/taildrop/ext.go','feature/taildrop/peerapi.go','feature/taildrop/send.go','feature/taildrop/fileops_fs.go')) {
        Copy-Item -LiteralPath (Join-Path $metadata.Dir $patchFile) -Destination (Join-Path 'upstream/tailscale' $patchFile) -Force
        (Get-Item -LiteralPath (Join-Path 'upstream/tailscale' $patchFile)).IsReadOnly = $false
    }
    & python (Join-Path $PSScriptRoot 'patches/apply.py')
    if ($LASTEXITCODE -ne 0) { throw 'Taildrop patch failed' }
    & $goExe mod tidy
    if ($LASTEXITCODE -ne 0) { throw 'Go dependency resolution failed' }
    if (-not $SkipTests) {
        & $goExe test -tags ts_omit_logtail ./...
        if ($LASTEXITCODE -ne 0) { throw 'Native tests failed' }
        & $goExe test -tags ts_omit_logtail tailscale.com/feature/taildrop -run Vox
        if ($LASTEXITCODE -ne 0) { throw 'Taildrop adapter tests failed' }
    }
    if ($TestOnly) { return }
    if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
        $env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
    }
    if (-not (Test-Path -LiteralPath (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
        throw 'Set JAVA_HOME to an installed JDK 21 directory'
    }
    if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME)) {
        $env:ANDROID_HOME = $env:ANDROID_SDK_ROOT
        if ([string]::IsNullOrWhiteSpace($env:ANDROID_HOME)) {
            $env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
        }
    }
    if ([string]::IsNullOrWhiteSpace($env:ANDROID_NDK_HOME)) {
        $env:ANDROID_NDK_HOME = Join-Path $env:ANDROID_HOME 'ndk\28.2.13676358'
    }
    # Old pinned gomobile builds CC as a command string. Keep explicitly supplied
    # SDK/NDK locations, using an existing 8.3 path only when whitespace requires it.
    foreach ($variableName in @('ANDROID_HOME', 'ANDROID_NDK_HOME')) {
        $directory = [Environment]::GetEnvironmentVariable($variableName, 'Process')
        if (-not (Test-Path -LiteralPath $directory -PathType Container)) {
            throw "Install the Android SDK and NDK 28.2.13676358; $variableName does not exist: $directory"
        }
        $directory = (Get-Item -LiteralPath $directory).FullName
        if ($directory -match '\s') {
            $fileSystem = New-Object -ComObject Scripting.FileSystemObject
            $directory = $fileSystem.GetFolder($directory).ShortPath
            if ($directory -match '\s') {
                throw "Pinned gomobile needs SDK/NDK paths without spaces or working Windows 8.3 paths; set $variableName to a path without spaces"
            }
        }
        [Environment]::SetEnvironmentVariable($variableName, $directory, 'Process')
    }
    $ndkProperties = Join-Path $env:ANDROID_NDK_HOME 'source.properties'
    if (-not (Test-Path -LiteralPath $ndkProperties) -or
        (Get-Content -LiteralPath $ndkProperties -Raw) -notmatch '(?m)^Pkg\.Revision\s*=\s*28\.2\.13676358\s*$') {
        throw 'ANDROID_NDK_HOME must point to Android NDK 28.2.13676358'
    }
    $env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
    & $goExe install golang.org/x/mobile/cmd/gomobile
    if ($LASTEXITCODE -ne 0) { throw 'gomobile build failed' }
    & $goExe install golang.org/x/mobile/cmd/gobind
    if ($LASTEXITCODE -ne 0) { throw 'gobind build failed' }
    # init installs gobind@latest. Binding uses no OpenAL, so initialize its
    # directory directly and retain the tools installed from our locked graph.
    New-Item -ItemType Directory -Force -Path (Join-Path $env:GOPATH 'pkg/gomobile') | Out-Null
    & python (Join-Path $PSScriptRoot 'verify_mobile_tools.py')
    if ($LASTEXITCODE -ne 0) { throw 'Unpinned gomobile/gobind executable' }
    & (Join-Path $env:GOBIN 'gomobile.exe') bind -target android/arm,android/arm64,android/386,android/amd64 -androidapi 26 -tags ts_omit_logtail -ldflags '-linkmode=external -extldflags=-Wl,-z,max-page-size=16384' -o build/voxnet.aar ./voxbridge
    if ($LASTEXITCODE -ne 0) { throw 'Native AAR build failed' }
    & python (Join-Path $PSScriptRoot 'notices.py')
    if ($LASTEXITCODE -ne 0) { throw 'Dependency notices generation failed' }
    & python (Join-Path $PSScriptRoot 'verify_aar.py')
    if ($LASTEXITCODE -ne 0) { throw 'Native artifact validation failed' }
    Write-Output "Native AAR: $(Join-Path $PSScriptRoot 'build/voxnet.aar')"
} finally { Pop-Location }
