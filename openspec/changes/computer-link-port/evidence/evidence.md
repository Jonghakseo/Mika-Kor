# Verification evidence for computer-link-port (issue #392)

Branch `feat/392-computer-link-port` (based on main `8d61573e`).

## Unit tests (all green)

- `:core:test :core:cliTest :app:testDebugUnitTest` pass; the i18n check (2187 resources × 10 languages) and
  `updateReadme` (no diff) pass.
- New cases (`McpSettingsTest`):
  - `portChangePersistsAndReloads`: changing to 9123 is persisted, takes effect on reload, and does not affect the switches
  - `portOutsideRangeIsRejected`: 1023/65536/0/-1 throw IllegalArgumentException and nothing is written to disk
  - `handEditedPortInFileStillRead`: a port written into mcp.json by hand before the change is still read as is (compatibility with existing configurations)

## Real-device verification (Huawei Mate X2, TET-AN50, 2026-11-08)

- Package: `:app:assemblePerf` arm64 perf build, installed over the existing one with `adb install -r` (0.1.38 → this branch).
- The USB computer connection stayed on throughout the verification (set up via `connect-computer.sh`), i.e. the hot path.

| # | Step | Result | Evidence |
| --- | --- | --- | --- |
| 1 | Baseline: connection set up on the default port | `mcp-usb.json` port 8765; after `adb forward tcp:8765`, `/api/v1/tasks` responds normally | — |
| 2 | Settings > Connect a computer > Advanced settings | The new "Listening port" row shows 8765, with the footnote "Port 8765. USB access turns off after a phone restart." | 01-port-row-default.png |
| 3 | Tap the row to open the dialog | The "Default (8765)" shortcut option + a custom input field (digits only, at most 5 digits), with all explanatory text present | 02-port-dialog.png |
| 4 | Apply custom 9123 | The row value becomes 9123; the content of `connect-computer.sh` changes to `tcp:9123`; `port`/`api_url`/`forward` in `mcp-usb.json` are all 9123; connections to the old port 8765 are refused (hot rebind done); after `adb forward tcp:9123` the API works; the foreground service notification reads "Connected through USB on port 9123 (this phone only)" | 03-port-changed.png |
| 5 | Restore "Default (8765)" | The row value returns to 8765, the script/info/notification all return to 8765, and the API is usable again | 04-port-restored.png |

- Midway, curl to 8765 failed for a while; investigation showed that the computer-side `adb forward` was lost after the phone locked and unlocked (`adb forward --list`
  showed only 9123), while the phone-side listener was there the whole time (`/proc/net/tcp6` loopback 8765). Not an app problem; recreating the forward restored it.
  Recorded here to avoid misdiagnosis.
- All screenshots are of Mika's own settings page and contain no personal information; each one was checked by eye.
- After verification the USB connection was turned off and all adb forwards were cleared; no state changes were left on the phone.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
