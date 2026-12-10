## Context

The current `base-config` in `app/src/main/res/xml/network_security_config.xml`: `cleartextTrafficPermitted="true"` (cleartext is allowed for http model services on the local network, see the comment and the `LocalHosts` hint), and trust-anchors declares only `system`. Android's rule: once anchors are declared explicitly, user CAs are never trusted, so even with a company CA installed, self-signed endpoints cannot be reached (#361). There are many outbound HTTPS channels (model APIs, search, downloads, the browser, MCP, OTLP...), and OkHttp clients are built separately in 12 places (there is a wrapping point `NetProxy.shared.client()`, but not everyone goes through it).

## Goals / Non-Goals

**Goals:**
- CAs installed by the user are trusted by all outbound HTTPS channels, so self-signed endpoints on a corporate intranet work without root.
- The smallest possible change (one declarative line + a comment), without touching any Kotlin networking code.

**Non-Goals:**
- No settings toggle / per-endpoint pinned trust (options 2/3 in the issue): client construction is scattered, so the scope of runtime hot switching would get out of control; if needed, the maintainer can tighten it on top of this.
- The existing permission for cleartext http is not changed, and the core module is not touched.

## Decisions

**Add `<certificates src="user"/>` to `base-config`, rather than a custom TrustManager at runtime.**
- One declaration covers every channel (including clients added in the future), with no gaps; the TrustManager approach would have to change 12 places client by client, and missing one gives the hard-to-diagnose problem of "some connect and some don't".
- Consistent with the existing precedent: the config already allows global cleartext http for "services the user runs themselves"; trusting user CAs is the same stance and a smaller relaxation (installing a CA requires the user to actively do it and confirm in the system settings, while cleartext has no barrier at all).
- debug and release share this single config in main, so liveness probing during debugging benefits as well.

**The guard test goes in `app/src/test` (Robolectric/JUnit reads the resource and parses the XML); no behavior-level real-device automation.**
- Certificate trust behavior is decided by the system network stack parsing this XML and cannot be produced in a unit test; a manual test on a real device (install a CA -> connect to a self-signed endpoint) carries the behavior verification, and the test only guards against the regression of "someone deletes this line by mistake in the future".

## Risks / Trade-offs

- [Traffic can be decrypted once a malicious user CA is installed on the device] -> the attack presupposes that the attacker can already install a certificate in the victim device's system settings; under the same premise, the cleartext permission has long allowed unencrypted direct connections, so the attack surface does not grow because of this. The PR description spells out this trade-off for the maintainer.
- [The maintainer may prefer a settings toggle (off by default)] -> this change does not conflict with that: when the toggle approach lands, the anchors can be changed back to system and the user anchor made dependent on the toggle; explained in the PR.
- [Whether Robolectric's resource parsing reads xml/] -> xml/ resources can be read in unit tests through `XmlResourceParser` or directly as a file stream; verify the read path first during implementation, and if it does not work, fall back to reading the file from a path relative to the repository and asserting on it (still guarding the same fact).

## Migration Plan

Takes effect as soon as it is merged, with no data migration; rollback = delete that line.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
