# Design: customizable computer connection port (issue #392)

## Context

`McpSettings` (mcp.json) already supports `port` when reading (1024–65535, default 8765), but there is no way to write it; at runtime the whole chain is dynamic:
- `McpRuntime.startServer` builds `RemoteHost` with `settings.port` (a bind failure throws → `McpServerState.Failed`)
- `sync()`, while USB is on, publishes `mcp-usb.json` with the actually bound port (`McpUsb.info(port,…)`; the `forward` command comes from the same source)
- `writeUsbScript()` generates `connect-computer.sh` with `settings.port` (the content includes the port; it is rewritten only when it changes)
- the CLI reads the port from `mcp-usb.json` on every call, so it needs no change
- the `McpService` notification text includes the port, and `onStartCommand` rebuilds it every time

## Goals / Non-Goals

**Goals:** the port can be changed in the Advanced section and takes effect immediately on save (rebind / rewrite the script / republish / replace the notification); existing hand-written configurations stay fully compatible.

**Non-Goals:** the CLI/Skill side, the relay gateway (relay), automatic retry on another port (when the port is taken, reporting and showing the error is enough, consistent with current behaviour).

## Decisions

1. **`McpSettings.setPort(port: Int)`; `port` changes from `val` to `@Volatile private var` + getter.**
   The validation rule used when reading (1024–65535) is used as is for the setter: beyond `require`, nothing is silently corrected. The UI dialog enforces the range first, and the storage layer is the last resort. `save()` already writes the `port` field, so the format does not need to change.

2. **Rebinding on a port change goes in `sync()`: if `host != null && (hostListen != want || host!!.boundPort != settings.port)`, call `stopListener()`.**
   `RemoteHost` binds the exact port (throws if it is taken), and `boundPort` is the port actually being listened on, so it can serve as the basis for detecting a change. No extra hostPort field is introduced.

3. **The entry point `McpRuntime.setPort(port)` = `settings.setPort` + `writeUsbScript()` + `apply()`.**
   `apply()` reuses the existing path of the switches: if either one is on → `ensureRunning()` restarts the service → `onStartCommand` rebuilds the notification + `sync()` (rebind + republish the info); if both are off → only the setting is saved and the script rewritten. `writeUsbScript` is idempotent (it does not write to disk if the content is unchanged).

4. **The UI goes in the "Advanced" section (which currently has only the USB/network switches and the port footnote).**
   The port footnote is upgraded to a tappable "Listening port" row + dialog: a preset "Default (8765)" + a numeric input (at most 5 digits, digits only); the Apply button is enabled only for 1024–65535. `ComputerAccessUi` gains `onPortChange: (Int) -> Unit`, passed down to the lower layers in the same shape as the other callbacks.

## Risks / Trade-offs

- [Changing the port while running drops the session of an already connected computer] → that is exactly the purpose of changing the port (moving to a usable port); `mcp-usb.json` is republished + the script shows the new `forward` command, so the computer side just reconnects; this is the same kind of disruption as changing the token, and a smaller one.
- [A brief moment of unavailability during the hot rebind] → toggling a switch already goes through stopping/starting the service, the same path; when binding fails, `McpServerState.Failed` shows the reason as usual and the user can pick another port.
- [Range validation in two places (UI + require)] → the UI handles the experience and the storage layer is the last resort; the rule comes from the same constant (1024..65535 already exists on the reading side).

## Migration Plan

Purely additive: the default behaviour does not change; users who wrote `port` by hand keep working as before. Rolling back means reverting the code; old code can also read the valid port field that is now written to mcp.json.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
