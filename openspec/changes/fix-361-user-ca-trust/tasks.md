## 1. Configuration and guard test

- [ ] 1.1 Branch `fix/361-user-ca-trust` from the latest main (use a worktree; do not touch uncommitted changes in the user's workspace)
- [ ] 1.2 `network_security_config.xml`: add `<certificates src="user"/>` to trust-anchors and update the comment to explain the reason (the same rationale as the cleartext http precedent)
- [ ] 1.3 Add a guard test under `app/src/test`: parse the XML and assert that trust-anchors contains both `system` and `user`, and that `cleartextTrafficPermitted` is still true

## 2. Verification

- [ ] 2.1 `./gradlew :app:testDebugUnitTest` all green
- [ ] 2.2 Real-device verification: start a self-signed HTTPS endpoint on the local computer → with no CA installed, connecting to it from inside the app fails → after installing a user CA (requires unlocking the phone) it succeeds; save screenshots/UI dumps as evidence in `openspec/changes/fix-361-user-ca-trust/evidence/`
- [ ] 2.3 Public endpoint regression: normal provider connections are unaffected (connect to a model once, or open an https page in the built-in browser)

## 3. Wrap-up

- [ ] 3.1 Commit in Chinese and write the PR description (link #361, put the measured evidence on the first screen, spell out the security trade-off and the Non-Goals); after the user confirms, push to the fork and open the PR

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
