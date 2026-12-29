# Shared desktop service recovery

December 4, 2026 (America/Chicago). Runtime repair for the report that AI Chat and
call transcripts stayed connecting after selecting the shared Tailscale desktop.

## Findings and recovery

- Both existing Windows tasks were Ready/stopped, with no listener on the PC's
  Tailscale address at TCP 8767 or 8766. The chat task's recorded last result was
  `0xC000013A`; the transcript task's was `1`. These exit codes do not establish
  why the original processes stopped.
- Both private configurations still used `auth_mode: tailnet`. The Android
  shared-selection/request paths were inspected; no new source defect was
  established. The top panel confirms selection and phone Tailscale status,
  rather than either desktop service's availability.
- Started the existing tasks with the existing configurations, environments,
  identities and queues. Chat needed one controlled restart after its scheduled
  read-only configuration check stalled. Only verified task-owned orphaned
  validation processes were terminated. Direct validation passed, and the
  restarted scheduled helper subsequently opened its listener.
- Both tasks were verified Running with their correct private listeners. No
  helper/app code, credentials, authentication mode or task settings were changed.
  A temporary chat-wrapper priority diagnostic was restored to its original value.
  The unrelated listener on a different interface was preserved.

## Fresh checks and limits

- Both services recognized both configured phone identities using actual
  Tailscale WhoIs and current network-map membership, without exposing identifiers
  or call/chat contents.
- Invalid credentials returned HTTP 401 on both services. Token-free requests
  from this desktop itself returned HTTP 403 on both services, as expected for
  a source that is not an eligible phone peer in its own network map. Initial
  chat probes timed out during startup; a later 25-second-bounded probe returned
  403. These checks do not prove phone-to-PC HTTP access or steady-state latency.
- Chat had three completed runs and no pending conclusion saves. The transcript
  snapshot contained 272 complete, three failed and 41 queued jobs; 271 results
  had phone-save acknowledgements. An interrupted summarizing row recovered to
  the queue. Backlog completion or new model output was not verified.
- No phone was connected over ADB. The user was asked to refresh AI Chat and
  retry Check recordings; physical end-to-end acceptance remains pending.
- No synthetic inference request, LM Studio/Hermes/AutoDev configuration change,
  inference-lock removal, APK build/install or release publication was performed.
- `git diff --check` passed for tracked changes. The setup guide now explains
  how a successful desktop selection can coexist with stopped PC helpers.

The underlying cause of the original service exits and the transient chat
startup delay remains unproven. Existing sign-in startup/retry settings remain
in place; a new Windows sign-in was not exercised.
