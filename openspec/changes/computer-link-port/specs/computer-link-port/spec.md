## ADDED Requirements

### Requirement: The user can customize the computer connection's listening port
Settings > Connect a computer > Advanced SHALL provide a "Listening port" editing entry point that allows the port to be changed to an integer between 1024 and 65535 (the default 8765 can be restored with one tap). Invalid input SHALL be stopped in the dialog and not written to storage.

#### Scenario: Change the port and have it take effect immediately
- **WHEN** the computer connection (either USB or network) is on and the user changes the port from 8765 to 9123
- **THEN** the service listens again on the new port; `connect-computer.sh` is rewritten to forward 9123; the USB connection info file `mcp-usb.json` is republished (`port`/`api_url`/`forward` all use the new port); the foreground service notification shows 9123

#### Scenario: Change the port while not listening
- **WHEN** the computer connection is off and the user changes the port
- **THEN** the setting is saved and the script is rewritten for the new port; the next time the connection is turned on it listens directly on the new port

#### Scenario: An invalid port is rejected
- **WHEN** the user enters 80, 70000 or something that is not a number in the dialog
- **THEN** the Apply button is disabled and the range is shown; the setting is not written to disk

### Requirement: Port reading is compatible with existing behaviour
When no port has been customized, everything SHALL stay as it is: the default is 8765; a valid `port` field already written into `mcp.json` (which could previously only be edited by hand) SHALL still be read and listened on.

#### Scenario: A custom port in an old settings file
- **WHEN** `"port": 9123` has already been written into `mcp.json` by hand
- **THEN** the UI shows 9123 and the service listens on 9123, the same as before the change

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
