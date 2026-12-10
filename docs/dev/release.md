# Releasing

## Steps

The mechanical steps are done by `tools/release/release.py`, which checks every step and stops on an error (it uses only the standard library and needs git, gh and the Android SDK):

1. `python3 tools/release/release.py prepare [X]`: confirms that main is clean and matches the remote, increments `versionCode` by 1, changes `versionName` to the new version (by default the patch number plus 1), commits `release: bump version to X (versionCode N)` (locally only), runs `./gradlew :app:assembleRelease` (once the packages are built, `signReleaseApks` runs automatically right after), and then checks the package name, version number and release key certificate of both packages. Under `app/build/outputs/apk/release/` you get:
   - `Mika-vX.apk`: the all-architecture package;
   - `Mika-vX-arm64.apk`: a smaller package that carries only the arm64-v8a native libraries.
   If the build fails, fix it and then run `./gradlew :app:assembleRelease` and `release.py verify`; do not rerun `prepare` (the version number would be incremented again).
2. `python3 tools/release/release.py changes` lists the commits since the last tag; write the release notes the way earlier versions were written: three sections, new features, improvements and fixes, describing changes users can notice.
3. `python3 tools/release/release.py publish X <release notes>`: pushes main, tags `vX`, creates the `Mika vX` release and marks it as latest, uploads the all-architecture package first and then the arm64 package, and finally checks the remote attachments.

The script comes with its own tests: `python3 -m unittest discover -s tools/release`.

The in-app update check reads the latest GitHub release and only accepts an attachment with the same package name, a higher version and a matching signature; see `about/ApkUpdater.kt` for details.

## Signing

### Two keys

- **Old certificate**: versions 0.1.54 and earlier were all signed with the debug certificate of one development machine (`CN=Android Debug`, SHA-256 `11d82266…3fa8`).
- **Release key**: from 0.1.55 on, new packages are all signed with the release key (`CN=Mika, O=wangzan101`, SHA-256 `83a8dbc6…27d2`).

Signing uses the key rotation of APK Signature Scheme v3. `app/signing/mika.lineage` in the repository is the rotation proof: it is signed with the old certificate and declares the release key as its successor. This file contains only certificates and signatures, no private key, and can be public.

When `signReleaseApks` signs the packages, it passes both signers together with this rotation proof to `apksigner sign` and sets `--rotation-min-sdk-version 28`. That way phones with an old version installed (minSdk 29, all of which recognize v3) can upgrade in place, and the signing history the system records is "old certificate → release key".

Every future version must be signed this way: with the rotation proof, using both keys.

### Local configuration

Neither the two keys nor the passwords go into the repository; they live only on the computer used for releasing:

```properties
# ~/.gradle/gradle.properties
mikaReleaseStoreFile=/Users/<you>/.mika-signing/mika-release.p12
mikaReleaseStorePassword=<release keystore password>
mikaReleaseKeyAlias=mika-release
mikaOldStoreFile=/Users/<you>/.mika-signing/mika-old-debug.keystore
```

The old certificate's keystore is the Android debug keystore (password `android`, alias `androiddebugkey`). A copy of it was made in `~/.mika-signing/`, so it does not depend on `~/.android/debug.keystore` still being there.

If any of these entries is missing, `signReleaseApks` is skipped and only `*-unsigned.apk` is left. Contributor and CI builds are not affected.

### Backup

The two keystores under `~/.mika-signing/`, plus the password of the release keystore, must each be stored in at least two other places, for example a password manager, encrypted cloud storage and offline storage. If any one of them is lost, future versions can no longer be installed over the existing app; users would have to uninstall and reinstall, and their data would be lost.

### Moving to another computer

1. Copy the two keystores to the new computer.
2. Write `~/.gradle/gradle.properties` in the format above.
3. Run `./gradlew :app:assembleRelease` once.
4. Check with `apksigner verify --print-certs`: the certificate in the output should be the release key (`83a8dbc6…`).

### Verification

- **Signature**: `apksigner verify -v --print-certs <package>` should show that verification with v3 passes and the certificate is the release key.
- **In-place upgrade**: on an emulator with an old version installed, `adb install -r <package>` should succeed, with `firstInstallTime` unchanged. The `past signatures` of `dumpsys package com.wangzan101.mika` should contain both the new and the old certificate.

### One-time effect after the key rotation

The phone helper (`HelperProcess`) records Mika's certificate fingerprint when it starts. On the first upgrade after the key rotation, an old helper that is still running finds that the fingerprint doesn't match and exits on its own. This is the same as after an ordinary Mika update: Mika starts the helper again with the new fingerprint; if it cannot start it, restarting once by following the guide is enough.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
