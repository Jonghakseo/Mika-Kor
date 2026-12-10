# fix-361-user-ca-trust real-device verification record

Date: 2026-11-11 · Device: Huawei Mate X2 (TET-AN50, API 31, not screen-locked) · Branch: `fix/361-user-ca-trust` (based on origin/main c8178d21)

## Method

Simulate the corporate intranet scenario of issue #361, entirely on a real device:

1. On a computer, use openssl to create a "company internal CA" (`CN=Mika Test Internal CA`, fingerprint in ca-fingerprint.txt) + a server certificate issued by it (SAN: IP 127.0.0.1); mock-endpoint.py starts an OpenAI-compatible HTTPS endpoint (GET /v1/models, POST /v1/chat/completions) listening on 127.0.0.1:8443.
2. `adb reverse tcp:8443 tcp:8443`; on the phone, Mika adds a custom provider with `https://127.0.0.1:8443/v1`, so the link does not depend on Wi-Fi.
3. There is only one variable between the compared runs: whether the user CA is installed or not (system Settings > Security > More security settings > Encryption & credentials > Install from storage).

## Timeline

| Time | Step | Result |
|---|---|---|
| 15:14 | Build a debug package with the fix and install it, add a provider pointing at the self-signed endpoint (**CA not installed**) | **"Connection failed: Couldn't reach this address, check the network and the base URL"**, and the server received no HTTP request (TLS handshake rejected). Screenshot `02-before-ca-install.png` |
| 15:18 | Install the test CA in the system settings; `cn=mika test internal ca` appears in the credentials list (user credentials) | — |
| 15:20 | Same app, same address, "Test and save" again | **"Connected · 1 model"**, the provider is saved; the server receives `GET /v1/models` and `POST /v1/chat/completions` (the TLS trust chain works). The notice "internal-test-model didn't pass the test: it doesn't call tools" was because the mock could not yet return tool_calls at that point; it is a check of model capability and has nothing to do with certificates. After upgrading the mock, the end state was still Connected. Screenshot `03-fixed-apk-ca-installed-connected.png` |
| 15:26 | (Additional control) Build an APK from the same source with `<certificates src="user"/>` removed, install it and replay the add flow | Automated taps on the Compose form missed "Test and save" several times, so no stable UI conclusion was obtained; this control was not included in the chain of evidence. After reinstalling the fixed package, the end state was re-verified as "Connected". Note: "explicitly declaring a system anchor rejects user CAs" is documented Android platform behavior, and the issue author has also tested it, so the conclusion does not depend on this control |

## Conclusion

- On the fixed package, the only variable before and after installing the CA was the extra test CA in the user trust store, and the behavior flipped from "Connection failed" to "Connected", confirmed by the server log at the same time: after `<certificates src="user"/>` is added to `base-config`, endpoints issued by a corporate internal CA can be reached without root.
- Regression on public endpoints: before and after installing the CA, the user's "Zhipu Coding Plan" provider stayed "Connected · 12 models" and was not affected.

## Cleanup on the device (done)

The test provider has been deleted (the provider list only has the user's original entries); the test CA has been removed from the user credentials; `/sdcard/Download/mika-test-ca.crt` has been deleted; the `adb reverse` has been removed; the mock endpoint has been stopped. The CA private key exists only in /tmp on the computer and was not committed to the repository.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
