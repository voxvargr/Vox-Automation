# Shared Tailscale desktop (0.9.8)

AI Chat and call transcripts use one desktop selection on the main screen.
The **Tailscale desktop** panel sits with the everyday controls, above the
collapsible feature sections.

1. Tap **Tailscale sign in / status** there and complete sign-in if needed.
2. Tap **Choose Tailscale desktop** and select the PC running both Vox helpers.
3. Open AI Chat, or select the recordings folder in Call transcripts and use
   **Check recordings**. Neither feature needs a connection file or token.

The PC still needs the chat helper on private TCP 8767 and the transcript worker
on private TCP 8766. Enable their `tailnet` authentication mode using the commands
in [the chat helper guide](../desktop-chat/README.md) and
[the transcript worker guide](../desktop-worker/README.md). The desktop choice
does not install or start software on a selected device. A device without the
appropriate helper cannot serve that feature. Tailscale access rules still apply.

## Desktop selected, but chat or transcripts cannot connect

The top panel shows the saved desktop choice and this phone's Tailscale status.
It does not check either PC helper. A successful selection can therefore coexist
with stopped desktop helpers.

On the configured Windows PC, check the existing startup tasks:

```powershell
Get-ScheduledTask -TaskName 'Vox AI Chat Helper', 'Vox Call Transcript Worker'
```

Start a stopped helper with `Start-ScheduledTask -TaskName 'Vox AI Chat Helper'`
or `Start-ScheduledTask -TaskName 'Vox Call Transcript Worker'`. The transcript
worker resumes its existing queue. Confirm the chat helper is listening on the
PC's Tailscale address at TCP 8767 and the transcript worker at TCP 8766; a task
shown as Running can still be waiting during startup. Then refresh AI Chat and
retry **Check recordings**. Existing selections and queued work remain usable.

The optional [Windows desktop watchdog](../desktop-watchdog/README.md) checks both
helpers hourly as well as after sign-in. It starts stopped helpers, waits for
startup and requests a desktop notice if recovery fails. The desktop status
shortcut retains the latest result.

## Identity and access

The selected StableID is stored in encrypted Android no-backup storage. Each
connection verifies the actual socket's Tailscale identity before sending chat
content or recordings. The desktop verifies incoming peers with Tailscale WhoIs
and live tailnet membership. Shared devices from another tailnet are refused.
There is no publicly reachable listener or token copied between devices.

Token-free mode trusts devices in this private tailnet that can reach the helper.
Each phone still owns its own chats, uploads and transcript jobs by authenticated
StableID; another tailnet device cannot read or acknowledge those records.
Notification forwarding retains its separate approved phone-to-phone pairing.

## Updating and changing desktops

An in-place APK update preserves enrollment, settings, legacy private connection
records and saved work. Selecting the shared desktop explicitly enables the new
token-free path for both features. Existing imported connections remain available
as upgrade state until that selection.

Chat history and exact pending requests remain associated with their original
desktop. Switching back retrieves that desktop's local conversation state.
Accepted PC runs continue when the phone leaves chat or selects another desktop.
Queued recordings retain their original worker StableID and are never silently
sent to a replacement desktop. Select the original desktop to retrieve its work.

Host and emulator verification, actual private-tailnet connectivity, and physical
phone behavior are separate checks. See [0.9.8 verification](verification-0.9.8.md)
for the checks performed for this update.
