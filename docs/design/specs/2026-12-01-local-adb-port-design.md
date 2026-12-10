# Local adb port: starting the phone helper by itself without Wireless debugging

## Intent

Phone control relies on the built-in helper (`com.wangzan101.mika:helper`). When the helper is gone it has to be started again, and today Mika has only one way to start it by itself: Wireless debugging + pairing. Phones with no Wireless debugging option (tested on Nubia; phones on Android 10 and below don't have this option either) can only use the USB start command, so whenever the helper stops, Mika is updated or the phone restarts, the user has to plug in a cable and run `usb-start.sh` on a computer every time. That bar is too high for ordinary users.

The goal is to cut the number of times the cable is plugged in on these phones down to "at most once per boot": when the helper stops or Mika is updated, Mika starts it again by itself in the background, without the user noticing.

## Goals / not doing

- Goal: the user plugs in the cable once (after boot), and from then until the next restart, whenever the helper stops or Mika is updated, Mika can start the helper again by itself without a computer.
- Goal: this is a mechanism that stock Android (AOSP) already has, used as a general approach that works on all Android phones; phones with Wireless debugging still prefer the existing pairing route.
- Not doing: making the cable unnecessary after a reboot. After adbd restarts it goes back to USB only, and keeping the listening port requires root (`persist.adb.tcp.port`); the existing "Start the phone helper with root" covers that case.
- Not doing: changing the existing Wireless debugging pairing, Shizuku and root routes.

## How it works

Besides USB, stock Android's adbd can also listen on a TCP port: a computer runs `adb tcpip 5555` once over USB, and adbd restarts as "USB + TCP 5555", until the next boot. This port uses the old adb authentication (RSA keys), not the TLS pairing of Wireless debugging:

1. After connecting, adbd sends AUTH TOKEN (a random value).
2. The client signs it with its own RSA private key and replies AUTH SIGNATURE; if the key is already trusted, the connection is made directly.
3. If it is not trusted, the client sends AUTH RSAPUBLICKEY (public key + name), the phone shows "Allow USB debugging?", and after the user ticks "Always allow from this computer" and taps Allow, the key is recorded in the system's trusted list and future connections go straight through.

Mika's existing adb identity (`AdbIdentity`) is RSA-2048, and the public key format (`adbPublicKey`) is already used for pairing, so it is reused directly here. Mika connects to the local `127.0.0.1:5555`, which does not go through Wi-Fi, is not affected by AP isolation, and works even without a Wi-Fi connection.

## Approach

### 1. Connection: support the old RSA authentication

Today `AdbConnection` reports UNAUTHORIZED ("not a Wireless debugging port") when it receives AUTH during the handshake. Change it to:

- On AUTH TOKEN: sign with the identity's private key and reply SIGNATURE (adb's signing method: sign the 20-byte token in SHA-1 PKCS#1 v1.5 format).
- On another TOKEN (signature not accepted): send RSAPUBLICKEY, then wait for CNXN. This step waits for the user to tap Allow on the phone, so the timeout is relaxed to about 60 seconds, and meanwhile the UI says "In the dialog on the phone, tick Always allow, then tap Allow".
- On CNXN: connected, multiplexed just like the TLS route.

The handshake itself tells the two kinds of port apart: one that replies STLS is a Wireless debugging port, one that replies AUTH is a tcpip port, so no separate check is needed.

### 2. One command: open the port + start the helper

No separate setup branch; the existing USB start command is kept, with opening the port added in front:

```
adb tcpip 5555; sleep 3; adb wait-for-device; adb shell sh /sdcard/Android/data/com.wangzan101.mika/files/usb-start.sh
```

- When `adb tcpip` returns, adbd has often not restarted yet, so running `wait-for-device` right away lets it through immediately and the next command runs into `error: closed` (confirmed on a real device); hence the 3-second pause first. `sleep 3` works in bash, zsh and PowerShell.
- Joined with semicolons: if `adb tcpip` fails (for example, the system doesn't allow it), the helper is started as before, falling back to the current USB route.
- The port is fixed at 5555 (`AdbConnectPort.TCPIP_PORT`), with no scanning and no caching.

### 3. Authorization: ask once along with the helper handover

When a helper started from a computer is handed over (not paired, not using root, not using Shizuku), the engine asks only once within this process: connect to `127.0.0.1:5555` with the pairing key, hand over the public key if the signature is not accepted, the phone shows "Allow USB debugging", and after the user taps Allow, record "local port authorized". If the port isn't open the connection fails and nothing happens, the same as today.

### 4. Restarting the helper: placed before Wireless debugging in the engine

- `HelperRestart` gains `HelperRestart.LocalPort`: when the local port is authorized, it is used to start the helper again after it stops. The order is: if Wireless debugging has been paired, use `HelperRestart.Wireless`; next `HelperRestart.LocalPort`; then `HelperRestart.UsbCommand`.
- When the watchdog starts the helper and the local port is authorized, it starts it through 5555 first (needing neither Wi-Fi nor Wireless debugging). `BuiltinShellManager.launchHelper` and the local port share the same exec/handover code; only the way the connection is obtained differs.
- When the connection fails (the port is closed, most likely after a restart): if not paired, report `BuiltinShellFailure.UsbHelperStopped`, and the UI shows the USB command as before; if the key is no longer accepted (UNAUTHORIZED), clear the authorization flag. If paired, continue with Wireless debugging.
- `RecoveryPolicy` only handles recovery at boot and is unchanged. After Mika is updated, the existing restart logic brings up the engine, which naturally takes the path above.

### 5. UI

No new pages. The success page and the settings page give new explanations based on `HelperRestart.LocalPort` (in 13 languages): until the phone restarts, if the helper stops or Mika is updated, the helper comes back on its own without plugging in a cable; after a restart, plug in the cable and run the command once more. Everywhere else, `HelperRestart.LocalPort` is treated as `HelperRestart.UsbCommand` (show the USB command card, skip the Wireless debugging steps).

### 6. Possible later work

- For phones where Wireless debugging can't be found (Android 10 and below, the settings page can't be opened, vendors known to have removed the option), put the USB command first in the setup guide.
- On systems with aggressive background management, prompt on the completion page to add Mika to the autostart and battery-saving allowlists.

## Risks (noted only, no restrictions added)

- Once `adb tcpip` is on, adbd listens on 5555 on all network interfaces, and devices on the same local network can connect to this port. Someone connecting in still needs Allow to be tapped on the phone, but on public Wi-Fi this exposes a port that can be tried. It closes automatically after a restart.
- Running `adb tcpip` restarts adbd, which takes down running processes started via adb (including the previous helper); the command then starts the helper again.

## Testing

- Unit tests: old-style authentication connects when signing with a recognized key; an unrecognized key hands over the public key at `offerKey` and connects once allowed, otherwise reports UNAUTHORIZED; the engine asks for authorization only once when a helper started from a computer is handed over; when authorized but not paired, the helper is started through the local port, and when the port isn't open `BuiltinShellFailure.UsbHelperStopped` is reported.
- Real device (Nubia, no Wireless debugging), verified:
  1. After starting the helper, Mika hands over the public key via 127.0.0.1:5555, the phone shows "Allow USB debugging", and after allowing, the authorization is recorded.
  2. Kill the helper process, and Mika brings it back through the local port within a few seconds.
  3. Install a new version of Mika over the old one without opening Mika, and the helper comes up by itself within 5 seconds.
  4. After unplugging the cable and keeping the screen off for 3 minutes, both the port and the helper are still there.
- Real device (Honor, USB): confirmed that running `wait-for-device` right after `adb tcpip` without a pause runs into `closed`, and that it works after adding `sleep 3`.
- Not yet verified: the prompts and recovery after restarting the phone.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
