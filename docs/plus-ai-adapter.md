# +plus AI local adapter

Vox 0.10.0-alpha2/code 40 replaces the old Call transcripts section with
**+plus AI**. Stock Budgie can use its existing Custom (OpenAI-compatible)
cleanup provider through Vox. Budgie updates do not need to include Vox changes
while that API remains compatible. Other apps can use the same limited text API.
No PC, Tailscale connection, official Tailscale application or new VPN is involved.

## Requirements and setup

The adapter requires Android 14+ and original-publisher +PLUS AI v6 or newer
(`app.plusos.ai`). Vox itself still supports Android 12+. The provider's signer,
explicit exported service and permission are checked before binding. A working,
verified installed text model is required; Vox does not bypass catalog signature,
expiry or model verification. The currently public catalog was expired during
testing, so a clean emulator could not provide a legitimate real-model test.

1. Install this Vox APK as an update, preserving app data. Expand **+plus AI**.
2. Tap **Allow Vox to use +PLUS AI**, grant its permission, then **Refresh installed
   models** and choose an installed model. CPU is the default; GPU is optional.
3. Tap **Install HTTPS trust with root** and review the system-trust disclosure.
   Grant root when requested. Vox uses the existing root manager's native module
   installer and verifies the staged public certificate and boot script. Reboot
   manually. A successful installation message is not proof that trust is active.
4. Alternatively, **Prepare HTTPS trust module** exports a checksum-verified ZIP
   for manual installation through a compatible root manager. Export alone makes
   no system change. This is a certificate module, not an AI model or root installer.
5. **Create client API key**, label it Budgie and save the once-shown key.
6. **Enable local AI adapter**, then **Test selected model locally**. That test
   actually submits a small prompt to the selected provider model.
7. In stock Budgie, retain **Offline** speech recognition. Select AI cleanup
   **Custom (OpenAI-compatible)**, URL **`https://127.0.0.1:8768/v1`**, the exact
   selected model ID and the generated key. Choose Always cleanup and dictate.

The custom base address can also affect Budgie's custom transcription provider.
Vox implements text cleanup, not an audio transcription HTTP endpoint; retain
Budgie's offline recognition. Phone+ continues to own its separate call recording,
recognition and summaries. No cloud fallback is configured by Vox.

## Certificate installation and removal

Stock Budgie requires HTTPS with normal Android trust. Vox generates a unique
RSA/SHA-256 localhost server certificate and CA using Bouncy Castle. The CA signing
private key is discarded; only the localhost leaf key remains in private
`no_backup` storage with a SecureVault-wrapped PKCS12 password. APKs and module
ZIPs contain no private key. The public module is `vox_plus_ai_local_trust`.
Each Vox installation has different identity, so do not share modules between phones.

Installing this CA affects other applications using Android's system trust store
too. The UI explicitly discloses that scope. The root action supports native
KernelSU/KernelSU Next `ksud`, Magisk and APatch `apd` commands when available.
It never installs a root framework, reboots, changes SELinux enforcement or edits
other modules. A different existing Vox certificate, disabled module or pending
removal blocks silent replacement. Unsupported installers require manual export.
Actual root-manager CLI installation still needs physical phone acceptance.

On Android 14+, the boot script copies the current Conscrypt APEX trust store,
adds only Vox's public CA, applies ownership/context, and bind-mounts into the root
and zygote namespaces using `nsenter`. It uses a per-boot store, preserves current
platform roots, and has a bounded boot wait. Firmware may block these mounts;
review the module's `trust-status.txt` and test stock Budgie after reboot. That
file records script completion, not an independent client trust check.

Disable/remove the module in the root manager and reboot to revoke system trust.
Then stop the Vox adapter and revoke its API keys. Certificates expire after one
year; automatic renewal/replacement is intentionally not implemented. A missing,
expired or partially restored identity fails closed and requires deliberate trust
removal/re-provisioning. Do not clear Vox data or transplant its TLS/Keystore
state as a migration workaround. Existing Flash backup identity exclusions apply.

## Resource and request behavior

The foreground service starts only on explicit user action, is non-sticky, and
has no boot start, timer polling, wake lock, Tailscale lease or automatic retry.
An enabled listener blocks waiting for connections and shares Vox's ongoing
notification. Inactive request worker threads exit promptly. The only model-idle
deadline runs after work finishes; 30 seconds after the final job, if the queue
is empty, Vox calls the provider's `release()` and unbinds. New work cancels that
deadline. Another app, including Phone+, may retain its own provider lease, so
Vox cannot promise global model unloading or a measured battery percentage.

There is one active generation and at most four queued jobs. +PLUS AI can be busy
with another client; Vox returns a failure rather than interrupting it. Closing
the adapter rejects unstarted work. Accepted native work retains ownership until
the actual terminal callback or provider death. HTTP callers wait up to 110 seconds;
a client timeout does not authorize a global provider cancellation or new model.
Vox never invokes +PLUS AI's global `cancel()`. Unconfirmed provider outcomes are
quarantined for manual review and are never reported as freed. Re-enabling is
blocked while a prior Vox operation has not safely released its lease.

Requests stay on `127.0.0.1:8768`, require HTTPS and per-client Bearer keys, and
cannot select another host, backend, filesystem operation or tool. Keys are
random, independently revocable and hashed at rest in SecureVault. API calls
and model content are not logged by this adapter. The UI's status refresh reads
local state only and does not load models or poll HTTP services.

## API scope

- `GET /v1/models` lists the configured exact model ID without loading it.
- `POST /v1/chat/completions` accepts text system/user/assistant messages,
  one selected model, temperature and bounded token limits.
- Standard JSON completion results include only provider output `text`, with
  model provenance checked. Private thought fields are not exposed.
- `stream: true` returns buffered SSE after validation; it is not live token streaming.
- Bodies are limited to 128 KiB, message text to 48 KiB, messages to 128, and
  output tokens to 1–4096. Unsupported tools, images, audio and structured-output
  modes are rejected. This is a small compatible subset, not the entire OpenAI API.

Upstream protocol changes may require adapter updates. Apps that pin certificates,
use unsupported APIs or prohibit local addresses require separate integration.

## Retired transcription pipeline

Upgrade cancels old scan/upload/result jobs, disables the transcript components,
and removes the section. It preserves saved recordings, sidecars, settings and
recovery evidence. Old implementation classes remain for data compatibility,
with entry points rejecting new work. The Windows transcript scheduled task stays
disabled; its watchdog now handles AI Chat only. Existing desktop AI Chat,
notification forwarding, Tailscale identity and ordinary file transfers remain
separate. Do not re-enable the Windows pipeline to test this adapter.

## Dependencies

Bouncy Castle `bcpkix-jdk18on:1.80` and its transitive FOSS libraries use the
[Bouncy Castle licence](https://www.bouncycastle.org/about/license/).
The small +PLUS AI AIDL contract retains its GPL-3.0-only SPDX/upstream notices
from [the original source](https://github.com/plus-for-grapheneos/plus/tree/main/ai/src/main/aidl/app/plusos/ai).
Embedded Tailscale/native dependencies and APK signing identity are unchanged.
