# Embedded transport

In 0.10.0-alpha5 the pinned source is v1.106.7. SendFileWithRecovery adds
an optional per-batch test selected in Android. The default leaves the
upstream stack unchanged. In trial mode the node's gVisor TCP option is set
before PushFile and reset on return. New sockets created in that interval
can retain RACK. Idle PeerAPI connections are closed at each boundary to
avoid reusing the previous mode. Recheck the pinned zero default and option
semantics before the next upgrade. An explicit environment override prevents
the trial. The sampler reads the selected peer's route and node-wide TCP
retransmits off the body reader, then joins before terminal delivery.
See [the test procedure](../docs/taildrop.md).

This is a real tsnet Go bridge bound into the existing Vox application, without a
VpnService, standalone Tailscale daemon, system routes, or a public/LAN listener.
All notification HTTP sockets belong to tsnet on private tailnet TCP port 8765.
Taildrop uses the same enrolled node and upstream peer API.

## Reproduce

On Windows run `powershell -NoProfile -ExecutionPolicy Bypass -File native/build.ps1`.
The script downloads the SHA-256-pinned Go 1.27.4 Windows archive into ignored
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

Pins: Tailscale v1.106.7; stock Go 1.27.4; x/mobile
v0.0.0-20240806205939-81131f6468ab. The tools are installed within this module's
locked dependency graph because the old x/mobile standalone tool graph selects
x/tools incompatible with Go 1.27. No `tailscale_go` tag is used with stock Go.
The build creates gomobile's work directory directly instead of invoking
`gomobile init`, which silently installs `gobind@latest`. Before binding,
`verify_mobile_tools.py` checks both executables' embedded Go/module versions
against the locked graph. Android AAR binding does not use OpenAL initialization.
Build API 26; arm64, arm, amd64, 386; external native linking with
`-Wl,-z,max-page-size=16384`; `ts_omit_logtail` disables both remote uploader and
its local buffering implementation. The generated AAR is excluded from Git.
`go.mod` replaces tailscale.com with the
generated `upstream/tailscale` directory, so run the bootstrap before raw Go
commands on a fresh clone. Keep `go.mod`, `go.sum`, patch inputs, and tests in Git;
rebuild the downloaded toolchains, upstream tree, AAR, assets, and versions.json.

`prepare_upstream.py` records the authenticated module version, Go module sum
and original `go.mod` hash. Missing or changed provenance refreshes the complete
generated Tailscale tree through a staged directory swap, so files removed by
upstream cannot survive a version upgrade. A staging-copy failure preserves the
old tree. Matching provenance reuses the tree; the build still restores the four
patched upstream files before applying the adapter. Host regression checks:
`python tests/test_prepare_upstream.py` from the repository root.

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

`CallRequest(requestJSON, ownedFD)` is a separate synchronous worker-thread
client for the call-transcription companion on private TCP port 8766. The JSON
selects a stable `peerID`, UUID `id`, fixed `port`, `method`, exact `/voxcall/v1`
route, Bearer `authorization`, and bounded `timeoutMs`; upload also supplies
`size`, `sha256`, and base64url `metadata` containing matching size/hash. A
POST to `/jobs` streams at most 512 MiB from the adopted FD. GET `/jobs/{id}/text`
and `/json` stream at most 16 MiB to the adopted FD and require a matching
`X-Content-SHA256` response header; `maxBytes` may narrow the limit. Health and
job-status GETs and the small JSON acknowledgement POST use `ownedFD=-1`.
The method closes every adopted FD. `cancel(id)` also cancels a call request.
The chosen peer comes from local tsnet status, and WhoIs verifies the actual
dialed socket before the Bearer header or audio is sent. Proxies and HTTP
redirects are disabled. The JSON result reports transport `ok`, HTTP `status`,
small `body`, streamed `bytes`, and `sha256`; a non-2xx HTTP status remains a
transport-complete response for the Java coordinator to handle. A failed
download can leave partial bytes in its FD, so the coordinator must discard
that staging file and only commit on a matching successful result.

`ChatRequest(requestJSON, ownedFD)` is an independent client for the AI Chat
helper on private TCP port 8767. Its fixed `/voxchat/v1` routes cover discovery,
sessions, raw uploads, run admission/status, full-snapshot SSE and explicit Stop.
It verifies the actual PC socket with WhoIs before sending a credential or body,
disables proxies/redirects, and adopts/closes every supplied FD. Uploads are
hash-checked and capped at 25 MiB; JSON replies at 1 MiB; SSE streams at 32 MiB
and 20 minutes. Upload metadata has exactly id/session_id/name/mime/size/sha256.
SSE uses a destination FD; ordinary JSON uses -1. Six chat operations have their
own admission map and cannot consume the notification/call operation budget.
Cancellation closes only that network operation, never implicitly sending Stop
to the PC. Android screen leases reuse `ForwardRuntime`; there is no second
enrollment or VPN service. See [AI Chat](../docs/ai-chat.md).

Both desktop clients also accept explicit `authMode:"tailnet"` with an empty
`authorization` field for the shared desktop picker. This mode omits the HTTP
Authorization header entirely. Before dialing, it requires the selected StableID
in the current network map with a DNS name under the local daemon's current
tailnet suffix and no sharing identity. Before any HTTP header/body is sent, the
actual socket's WhoIs StableID and DNS name must match that peer; shared or
jailed identities are rejected. Tagged members of the same private tailnet are
allowed. Missing membership evidence fails closed. The fixed ports/routes,
stream limits and per-operation cancellation remain the same. Omitting
`authMode`, or using `"bearer"`, retains the imported credential protocol; an
empty legacy credential, unknown mode, or credential mixed into tailnet mode
is rejected rather than selecting another authentication method.

## Narrow version-pinned Taildrop adapter

`patches/apply.py` restores these changes against the authenticated v1.106.7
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

Upstream references: https://github.com/tailscale/tailscale/tree/v1.106.7,
https://github.com/tailscale/tailscale-android, https://go.dev/dl/.
Upstream Tailscale is BSD-3-Clause; retain its LICENSE and AUTHORS in the bundled
third-party notices alongside the dependency notices generated for releases.
