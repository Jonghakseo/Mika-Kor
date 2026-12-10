# Customizable computer connection port (issue #392)

## Why

On some phones a system service occupies port 8765, and when binding fails Mika's computer connection (MCP/CLI) cannot be used (issue #392). The settings store `McpSettings` actually already supports a `port` field (read and validated to 1024–65535, default 8765), and the whole runtime chain (service binding, the `mcp-usb.json` connection info, `connect-computer.sh`, the `adb forward` hint, the CLI reading the port dynamically) already uses this value; the only thing missing is a way to write it: there is no setter and no settings UI. Adding this last link is all that is needed.

## What Changes

- Settings > Connect a computer > Advanced gains a "Listening port" row: tapping it opens a dialog to edit it (1024–65535, with a shortcut option that restores the default 8765), and it takes effect on save.
- After saving: a listening service is hot-rebound to the new port (both the USB and the network modes count); `connect-computer.sh` is rewritten for the new port; while USB is on, `mcp-usb.json` is republished; the port in the foreground service notification is updated accordingly.
- Port validation reuses the existing rule on the reading side (1024–65535); invalid input is stopped in the dialog and not written to disk.
- The docs (docs/mcp.md and others) get one sentence saying the port can be changed in settings.

Not done: changes on the CLI/Skill side (the `mika` command already reads the port dynamically from `mcp-usb.json`); the relay gateway (relay, a public-network deployment unrelated to the phone's local port).

## Capabilities

### New Capabilities
- `computer-link-port`: the setting for the computer connection's listening port, hot rebinding, and the linked publishing of the script/info.

### Modified Capabilities

(No existing specs.)

## Impact

- `:app`
  - `settings/McpSettings.kt`: `port` is writable (`setPort`, range validation, persisted to disk)
  - `mcp/McpRuntime.kt`: `setPort()` (write the setting + rewrite the USB script + `apply()`); `sync()` rebinds the listener when the port changes
  - `mcp/ui/McpScreen.kt`: the "Listening port" row in the Advanced section + an edit dialog (`ComputerAccessUi` gains `onPortChange`)
  - `res/values*/strings_mcp*.xml` (10 languages)
- `docs/mcp.en.md` (or the corresponding paragraph in computer.md): one sentence of explanation
- Unit tests: McpSettings port storage/validation (app); if `McpUsb` already has a port pass-through test, add an assertion that the script contains the new port (core)

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
