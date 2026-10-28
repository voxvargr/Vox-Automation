# Embedded transport

This is a real tsnet Go bridge bound into the existing Vox application, without a
VpnService, standalone Tailscale daemon, system routes, or a public/LAN listener.
All notification HTTP sockets belong to tsnet on private tailnet TCP port 8765.
Taildrop uses the same enrolled node and upstream peer API.

## Reproduce

On Windows run `powershell -NoProfile -ExecutionPolicy Bypass -File native/build.ps1`.
The script downloads the SHA-256-pinned Go 1.27.3 Windows archive into ignored
`.tools`, authenticates Go modules through the checksum database, restores and
applies the exact upstream adapter, runs native tests, and produces
`native/build/voxnet.aar`. It respects explicit JAVA_HOME, ANDROID_HOME (or
ANDROID_SDK_ROOT), and ANDROID_NDK_HOME; defaults use Android Studio JBR and the
SDK under %LOCALAPPDATA%. NDK 28.2.13676358 remains required. Existing Windows
short SDK/NDK paths avoid the old gomobile compiler-command whitespace problem;
if 8.3 paths are unavailable, use SDK/NDK paths without spaces. TEMP and TMP are
left to the caller. `-TestOnly` bootstraps and runs host tests without needing an
Android SDK/JDK or packaging the AAR.

Linux x86_64 uses `bash native/build.sh`, with JAVA_HOME and ANDROID_HOME set and
the same installed NDK. ANDROID_SDK_ROOT is a fallback when ANDROID_HOME is unset;
an explicit ANDROID_NDK_HOME is honored and checked against the pinned version.
Bash, curl, tar, and sha256sum are required. The Linux script is provided for
reproducibility; Windows is the validated host. macOS and ARM build hosts are
not supported by this pinned bootstrap.

Pins: Tailscale v1.104.2; stock Go 1.27.3; x/mobile
v0.0.0-20240806205939-81131f6468ab. The tools are installed within this module's
locked dependency graph because the old x/mobile standalone tool graph selects
x/tools incompatible with Go 1.27. No `tailscale_go` tag is used with stock Go.
Build API 26; arm64, arm, amd64, 386; external native linking with
`-Wl,-z,max-page-size=16384`; `ts_omit_logtail` disables both remote uploader and
its local buffering implementation. The generated AAR is excluded from Git.
`go.mod` replaces tailscale.com with the
generated `upstream/tailscale` directory, so run the bootstrap before raw Go
commands on a fresh clone. Keep `go.mod`, `go.sum`, patch inputs, and tests in Git;
rebuild the downloaded toolchains, upstream tree, AAR, assets, and versions.json.

## Bridge contract

`NativeTransport` lazily binds `voxbridge.Node` on Android 8 or newer. The Java
wrapper supplies Keystore-backed small state reads/writes, metadata callbacks,
and Android interface/default-network snapshots. Both missing and unavailable
state are distinguished. Tailscale keys necessarily exist in process memory.
Before native startup Android receives explicit app-private TS_LOGS_DIR, XDG
cache/config, and TMPDIR locations. Upstream logpolicy still selects a log-state
directory when uploads are compiled out; Android has no ordinary HOME or writable
global temporary directory. HOME is never changed.

`start()` is asynchronous. `close()` is orderly and synchronous and belongs on
the serialized lifecycle worker. Recreate a new node after close, reusing state.
`command(JSON)` supports status, login, rename, peers, targets, receive, listen,
request/probe, waiting, deleteFile, and network. Login URLs travel only through
the `auth` callback. The old initial-netmap watch option is deliberately unused.
Notification requests verify the stable identity of the actual remote socket
before sending authorization headers or content. HTTP requests never redirect.

Files use owned file descriptors. `sendFile` starts an asynchronous operation;
`cancel(id)` cancels only that operation. `receiveFile` is a synchronous,
non-destructive worker-thread copy from a completed private spool. Each native
file descriptor is closed on every path; no whole-file byte arrays are used.
`outgoing` callbacks report accepted/failed/uncertain/canceled. Acceptance comes
from the actual upstream send response, not its advisory progress success flag.
FileTargets retains upstream authorization and Vox narrows the ordinary picker
to the same personal user and untagged targets.

## Narrow version-pinned Taildrop adapter

`patches/apply.py` restores these changes against the authenticated v1.104.2
source. It fails on unexpected source context. Upstream source remains generated
under ignored `upstream/`; the patch inputs and tests are reviewable here.

* Compile upstream filesystem FileOps for Android private storage. Upstream
  excludes it on Android and its SAF FileOps forces direct mode, which is not
  suitable for durable private receipt followed by separately recoverable export.
* Add a per-backend default-Off gate to the real Taildrop GET/resume/hash and PUT
  handler. Its private in-process LocalAPI control does not block outgoing file
  APIs, status, notifications, or another backend. Backend shutdown cancels and
  removes the gate so temporary sessions cannot retain old stacks.
* Cancel in-flight reads and writes on Off, and serialize finalization with the
  gate generation. If finalization has already acquired that boundary, Off waits
  for that durable commit; otherwise it cancels the transfer. Re-enabling cannot
  revive an older generation. Upstream auth and filename checks are retained.
* Journal an incoming UUID through encrypted state before receiving, and journal
  completion around private UUID-spool handoff before acknowledging. Completed
  receipts survive callback failure and recovery finds a handoff interrupted by
  process death. Resume with a nonzero offset retains the interrupted generation;
  a subsequent completed same-name send receives a new generation. Stock Taildrop
  supplies no end-to-end transaction ID, so a lost completion response can still
  cause a duplicate; exactly-once file delivery is not claimed.

Receiving is limited to two concurrent uploads, four protocol requests, 2 GiB
per file, a 2 GiB combined private incoming/outgoing staging budget, and a 256 MiB
free-space reserve. Quota is rechecked during bounded streaming. Interrupted
receipt metadata expires with upstream's one-hour partial-resume retention;
completed unsaved receipts are never pruned to hide storage pressure. Android
source grants, staging, export, and notification durable state belong to the Java
coordinators, not this transport.

Native and adapter tests exercise real registration, state-error handling,
default-Off/resume rejection, cancellation/finalization generation, per-backend
isolation, repeated intentional filenames, interrupted completion recovery, and
durable callback failure. They do not prove enrollment, stock-client Taildrop
interoperability, vendor screen-off behavior, or real network switching; those
require the documented device/tailnet checks.

Upstream references: https://github.com/tailscale/tailscale/tree/v1.104.2,
https://github.com/tailscale/tailscale-android, https://go.dev/dl/.
Upstream Tailscale is BSD-3-Clause; retain its LICENSE and AUTHORS in the bundled
third-party notices alongside the dependency notices generated for releases.
