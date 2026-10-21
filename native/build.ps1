param([switch]$TestOnly, [switch]$SkipTests)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent
$taskTools = Join-Path $repo '.tools'
$goRoot = Join-Path $taskTools 'go1.27.3/go'
$goExe = Join-Path $goRoot 'bin/go.exe'
New-Item -ItemType Directory -Force -Path $taskTools | Out-Null
if (-not (Test-Path -LiteralPath $goExe)) {
    $archive = Join-Path $taskTools 'go1.27.3.windows-amd64.zip'
    if (-not (Test-Path -LiteralPath $archive)) { Invoke-WebRequest 'https://go.dev/dl/go1.27.3.windows-amd64.zip' -OutFile $archive }
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne 'f26081f438319757f8a1b46d7d0b2c5ec7583d4038e485e0aa725cfde7885fff') { throw 'Pinned Go archive checksum mismatch' }
    Expand-Archive -LiteralPath $archive -DestinationPath (Join-Path $taskTools 'go1.27.3') -Force
}
$env:GOROOT = $goRoot
$env:PATH = "$(Join-Path $goRoot 'bin');$env:PATH"
$env:GOTOOLCHAIN = 'local'
$env:GOPATH = Join-Path $taskTools 'gopath'
$env:GOMODCACHE = Join-Path $taskTools 'gomod'
$env:GOCACHE = Join-Path $taskTools 'gocache'
$env:GOBIN = Join-Path $taskTools 'bin'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$env:ANDROID_HOME = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$env:ANDROID_NDK_HOME = Join-Path $env:ANDROID_HOME 'ndk\28.2.13676358'
# Old pinned gomobile builds CC as a command string; use the existing Windows
# short SDK path so an owner profile containing spaces cannot split the compiler.
$fileSystem = New-Object -ComObject Scripting.FileSystemObject
$env:ANDROID_HOME = $fileSystem.GetFolder($env:ANDROID_HOME).ShortPath
$env:ANDROID_NDK_HOME = $fileSystem.GetFolder($env:ANDROID_NDK_HOME).ShortPath
$env:PATH = "$env:JAVA_HOME\bin;$env:GOBIN;$env:PATH"
$env:TEMP = 'C:\jtmp'
$env:TMP = 'C:\jtmp'
New-Item -ItemType Directory -Force -Path $env:TEMP,$env:GOBIN,(Join-Path $PSScriptRoot 'build') | Out-Null
if ((& $goExe version) -notmatch 'go1\.27\.3 windows/amd64') { throw 'Wrong Go toolchain' }
if (-not (Test-Path -LiteralPath $env:ANDROID_NDK_HOME)) { throw 'Install Android NDK 28.2.13676358' }
Push-Location $PSScriptRoot
try {
    $metadata = & $goExe mod download -json tailscale.com@v1.104.2 | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0 -or $metadata.Error) { throw "Pinned Tailscale download failed: $($metadata.Error)" }
    if (-not (Test-Path -LiteralPath 'upstream/tailscale/go.mod')) {
        New-Item -ItemType Directory -Force -Path 'upstream/tailscale' | Out-Null
        Copy-Item -Path (Join-Path $metadata.Dir '*') -Destination 'upstream/tailscale' -Recurse -Force
        Get-ChildItem -LiteralPath 'upstream/tailscale' -Recurse -File | ForEach-Object { $_.IsReadOnly = $false }
    }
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
    & $goExe install golang.org/x/mobile/cmd/gomobile
    if ($LASTEXITCODE -ne 0) { throw 'gomobile build failed' }
    & $goExe install golang.org/x/mobile/cmd/gobind
    if ($LASTEXITCODE -ne 0) { throw 'gobind build failed' }
    & (Join-Path $env:GOBIN 'gomobile.exe') init
    if ($LASTEXITCODE -ne 0) { throw 'gomobile init failed' }
    & (Join-Path $env:GOBIN 'gomobile.exe') bind -target android/arm,android/arm64,android/386,android/amd64 -androidapi 26 -tags ts_omit_logtail -ldflags '-linkmode=external -extldflags=-Wl,-z,max-page-size=16384' -o build/voxnet.aar ./voxbridge
    if ($LASTEXITCODE -ne 0) { throw 'Native AAR build failed' }
    & python (Join-Path $PSScriptRoot 'notices.py')
    if ($LASTEXITCODE -ne 0) { throw 'Dependency notices generation failed' }
    & python (Join-Path $PSScriptRoot 'verify_aar.py')
    if ($LASTEXITCODE -ne 0) { throw 'Native artifact validation failed' }
    Write-Output "Native AAR: $(Join-Path $PSScriptRoot 'build/voxnet.aar')"
} finally { Pop-Location }
