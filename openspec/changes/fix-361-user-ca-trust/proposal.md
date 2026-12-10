## Why

OpenAI-compatible endpoints self-hosted on a corporate intranet (GPUStack / vLLM and the like) use certificates issued by an internal company CA, and Mika cannot connect to them: since `network_security_config` explicitly trusts only system certificates, Android no longer accepts CAs installed by the user (#361). The existing config already allows global cleartext http for the same scenario (model services on the local network), and the stance on the self-signed HTTPS path should be consistent: trusting CAs the user actively installed carries lower risk (the installation itself requires the user to act and confirm in the system settings).

## What Changes

- `app/src/main/res/xml/network_security_config.xml`: add `<certificates src="user"/>` to the trust-anchors of `base-config`; system certificates are trusted as before.
- Update the comment in that XML to explain why user CAs are accepted (the same reason as the cleartext http precedent: the user's own device, the user's own services).
- Unit test: a guard test asserts that the config declares both the `system` and the `user` anchor (to keep it from being deleted by mistake in the future and regressing #361).

## Capabilities

### New Capabilities
- `tls-trust`: which certificate anchors outbound HTTPS connections trust (system + user-installed), the certificate trust baseline covering all outbound channels such as model APIs, search, downloads and the browser.

### Modified Capabilities

(None: `openspec/specs/` is currently empty; this is the repository's first spec.)

## Impact

- Code: only one declaration in `app/src/main/res/xml/network_security_config.xml`, no change to Kotlin behavior; it takes effect for the trust chain of all outbound HTTPS at once (model APIs, web search, APK updates, the browser, MCP, OTLP and other OkHttp channels).
- Security trade-off: once user-installed CAs are accepted, someone who has installed a malicious CA on the device can decrypt Mika's traffic as a man in the middle; compared with the existing global cleartext http permission this does not widen the attack surface (cleartext has no encryption at all), and installing a CA requires the user to actively confirm in the system settings.
- Not done: no settings toggle (OkHttp clients are spread over 12 places, so the scope of runtime switching would get out of control; options 2/3 of issue #361 are left to the maintainer for when they are needed); the core module is not changed.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
