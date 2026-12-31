# +plus AI local adapter

Vox 0.10.0-alpha4/code 42 connects Budgie's Custom (OpenAI-compatible)
cleanup provider to +PLUS AI on the same phone. Other apps can use this limited text API.
No PC, Tailscale connection, official Tailscale application or new VPN is involved.

## Requirements and setup

The adapter requires Android 14+ and original-publisher +PLUS AI v6 or newer
(`app.plusos.ai`). Vox itself still supports Android 12+. The provider's signer,
explicit exported service and permission are checked before binding. A working,
verified installed text model is required; Vox does not bypass catalog signature,
expiry or model verification. The currently public catalog was expired during
testing, so a clean emulator could not provide a legitimate real-model test.

1. Update Vox in place and use [Budgie 2.5.0-beta.1](https://github.com/AIviary/Budgie/releases/tag/v2.5.0-beta.1)
   or newer. [Beta.2](https://github.com/AIviary/Budgie/releases/tag/v2.5.0-beta.2)
   fixes an accessibility crash. Expand **+plus AI** in Vox.
2. Tap **Allow Vox to use +PLUS AI**, grant its permission, then **Refresh installed
   models** and choose an installed model. CPU is the default; GPU is optional.
3. Tap **Create client API key**, label it Budgie and copy the once-shown key.
   Reusing a label replaces that client's previous key.
4. Tap **Enable local AI adapter** and wait for **Listening only on**. Try
   **Test selected model locally** to submit a small prompt directly to +PLUS AI.
5. In **Show Budgie setup**, copy the URL. In Budgie, open **AI services →
   Custom server** and enter **`http://127.0.0.1:8768/v1`** and your new Vox key.
   Budgie labels the key optional, but Vox requires it.
6. Keep **Speech to text** offline. Under **Cleanup**, select **Always** and
   **Custom (OpenAI-compatible)**. Pick the exact model ID shown by Vox and dictate.

HTTP is limited to this phone and provides no server authentication. Another
app could listen on the same port while Vox is stopped and receive your key
and text. Only use HTTP cleanup while Vox reports it is listening. If the port
is busy, stop using the endpoint until resolved.

The custom base address can also affect Budgie's custom transcription provider.
Vox implements text cleanup, not an audio transcription HTTP endpoint; retain
Budgie's offline recognition. Phone+ continues to own its separate call recording,
recognition and summaries. No cloud fallback is configured by Vox.

## One-time reset on upgrade

The first Vox startup removes the old adapter's model selection, CPU/GPU choice,
transport and all client key hashes. It deletes the private server key, wrapped
password and app-cached certificate and module exports. This applies even if
HTTP was selected in alpha3. The new adapter starts off with CPU selected and
no model or key. New settings and key hashes live separately, so interrupted
cleanup cannot revive an old key or invalidate a replacement. Cleanup retries
on the next process start if storage was unavailable.

Other Vox preferences, shared encryption keys, Tailscale, AI Chat and phone
automations stay in place. Vox does not clear Budgie data or +PLUS AI downloads.
Replace the previous key in Budgie. Reconfigure any other local API clients too.

No trust changes are required for HTTP. If you previously installed the **Vox
Local AI HTTPS trust** module (`vox_plus_ai_local_trust`), remove only that
module in your root manager and reboot to withdraw its trust. If you manually
installed the Vox Local AI CA in Android, remove that CA under user credentials.
Externally saved certificate and module copies remain where you exported them.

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

Requests stay on `127.0.0.1:8768`, require per-client Bearer keys over HTTP and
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

Clients requiring HTTPS or unsupported endpoints need separate integration.

## Retired transcription pipeline

Upgrade cancels old scan/upload/result jobs, disables the transcript components,
and removes the section. It preserves saved recordings, sidecars, settings and
recovery evidence. Old implementation classes remain for data compatibility,
with entry points rejecting new work. The Windows transcript scheduled task stays
disabled; its watchdog now handles AI Chat only. Existing desktop AI Chat,
notification forwarding, Tailscale identity and ordinary file transfers remain
separate. Do not re-enable the Windows pipeline to test this adapter.

## Dependencies

The small +PLUS AI AIDL contract retains its GPL-3.0-only SPDX/upstream notices
from [the original source](https://github.com/plus-for-grapheneos/plus/tree/main/ai/src/main/aidl/app/plusos/ai).
Embedded Tailscale/native dependencies and APK signing identity are unchanged.
