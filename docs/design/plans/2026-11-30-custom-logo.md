# Custom logo (in the app and in the floating window) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** In "Language and appearance" the user picks an image from the gallery, and the Mika logo in the app and in the floating capsule is replaced with it immediately; the default can be restored; the About page keeps the original logo.

**Architecture:** Copy the background image approach (`ui/theme/SkinImage.kt`): the image is stored at `files/logo/logo.webp`, `FeatureFlags` stores a version number and provides a change flow; a `rememberMikaLogoPainter()` reads the image by version number and falls back to `R.drawable.mika_launcher_art` when there is none, and every place that should change with it uses it.

**Tech Stack:** Kotlin, Jetpack Compose, `ImageDecoder`, SharedPreferences (`FeatureFlags`), JUnit (app unit tests use `FeatureFlagsCapsuleTest.MemoryPrefs`).

**Spec:** `docs/design/specs/2026-11-30-custom-logo-design.md`

## Global Constraints

- Storage path `files/logo/logo.webp`, square, side no longer than 512px, re-encoded (no EXIF), transparency kept.
- Version number 0 means the default logo; the preference key is `logo_version`.
- The About page (`about/ui/AboutScreen.kt`) is not changed and always shows the original logo.
- Don't touch the home screen icon, the small notification icon, or the app name.
- New strings must go into all 13 `strings_settings.xml` files (`StringResourcesTest` requires the keys to be the same in every language, and non-Chinese/Japanese languages must not contain Chinese characters).

## Review Focus

1. A very large photo (tens of megapixels) → must not run out of memory: scale down to the target size while decoding (the real-device step in Task 1 uses a full-size camera photo).
2. Portrait or landscape image → centre-cropped to a square, not distorted (Task 1 `squareCrop` tests).
3. The version number is still there but the file is gone (for example after a cleanup or restoring a backup) → fall back to the default logo, never show a blank (Task 2 real-device step: delete the file and re-enter).
4. Changing the image or restoring the default while the floating capsule is showing → the capsule refreshes immediately (Task 3 real-device step).
5. A file that can't be read → show a failure message and leave the existing logo untouched (Task 1 `import` returns false on failure, Task 3 Toast).

---

### Task 1: Storage: version number and import

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/settings/FeatureFlags.kt` (add next to the skin section; add the key in the companion)
- Create: `app/src/main/java/com/wangzan101/mika/ui/theme/LogoImage.kt`
- Test: `app/src/test/java/com/wangzan101/mika/settings/FeatureFlagsLogoTest.kt`
- Test: `app/src/test/java/com/wangzan101/mika/ui/theme/LogoImageTest.kt`

**Interfaces:**
- Produces (`FeatureFlags`): `fun logoVersion(): Long`, `fun logoVersionChanges(): Flow<Long>` (`callbackFlow` + `distinctUntilChanged`, same as `skinChanges`), `fun setLogoVersion(version: Long)` (`commit()`).
- Produces (`object LogoImage`): `suspend fun import(context: Context, uri: Uri): Boolean`, `fun clear(context: Context)`, `fun load(context: Context, version: Long): ImageBitmap?` (returns null when version is 0 or the file can't be read; only one copy is cached per process, keyed by version number), `fun squareCrop(width: Int, height: Int): LogoCrop`, `data class LogoCrop(val left: Int, val top: Int, val side: Int)`, `const val SIDE = 512`.

- [ ] **Step 1: Write the failing tests**

```kotlin
// FeatureFlagsLogoTest
@Test fun logoVersionDefaultsToZeroAndRoundTrips() {
    val flags = FeatureFlags(MemoryPrefs())
    assertEquals(0L, flags.logoVersion())
    flags.setLogoVersion(42L)
    assertEquals(42L, flags.logoVersion())
}
@Test fun logoVersionChangesEmitsNewVersion() = runBlocking {
    val flags = FeatureFlags(MemoryPrefs())
    val seen = async { flags.logoVersionChanges().take(2).toList() }
    yield(); flags.setLogoVersion(7L)
    assertEquals(listOf(0L, 7L), seen.await())
}

// LogoImageTest
@Test fun squareCropCentersLandscape() = assertEquals(LogoCrop(200, 0, 600), LogoImage.squareCrop(1000, 600))
@Test fun squareCropCentersPortrait() = assertEquals(LogoCrop(0, 200, 600), LogoImage.squareCrop(600, 1000))
@Test fun squareCropKeepsSquare() = assertEquals(LogoCrop(0, 0, 512), LogoImage.squareCrop(512, 512))
```

- [ ] **Step 2: Run the tests to confirm they fail**

Run: `./gradlew :app:testDebugUnitTest --tests '*FeatureFlagsLogoTest' --tests '*LogoImageTest'`
Expected: compilation fails (`logoVersion` and `LogoImage` are undefined)

- [ ] **Step 3: Implement the three `FeatureFlags` methods and `LogoImage`**

`import`: when decoding with `ImageDecoder`, use `setTargetSize` so the short side is scaled down to no more than `SIDE` (software allocator), then cut out a square according to `squareCrop`, write it as `WEBP_LOSSY` (Android 11 and later, otherwise `WEBP`) at quality 90 to a temporary file, then rename it; on success, `setLogoVersion(System.currentTimeMillis())`. On an exception, return false and leave the existing file untouched. `clear`: set the version to 0, delete the file, clear the cache.

- [ ] **Step 4: Run the tests to confirm they pass**

Run: same as Step 2
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/settings/FeatureFlags.kt app/src/main/java/com/wangzan101/mika/ui/theme/LogoImage.kt app/src/test/java/com/wangzan101/mika/settings/FeatureFlagsLogoTest.kt app/src/test/java/com/wangzan101/mika/ui/theme/LogoImageTest.kt
git commit -m "自定义 logo：存图与版本号"
```

### Task 2: Display: switch every place to the changeable logo

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/ui/components/Logo.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/chat/ui/AppNebula.kt:93`
- Modify: `app/src/main/java/com/wangzan101/mika/setup/ui/WelcomeScreen.kt:54`
- Not changed: `app/src/main/java/com/wangzan101/mika/about/ui/AboutScreen.kt`

**Interfaces:**
- Consumes: Task 1's `FeatureFlags.logoVersionChanges()`, `LogoImage.load(...)`.
- Produces: `@Composable fun rememberMikaLogoPainter(): Painter` (in `Logo.kt`). The `MikaLogo` signature stays the same.

- [ ] **Step 1: Add `rememberMikaLogoPainter()` in `Logo.kt` and make `MikaLogo` use it**

Per version number, `produceState` runs `LogoImage.load` on the IO thread; if it gets an image, use a `BitmapPainter`, otherwise `painterResource(R.drawable.mika_launcher_art)`.

- [ ] **Step 2: Replace `painterResource(R.drawable.mika_launcher_art)` in `AppNebula.kt` and `WelcomeScreen.kt` with `rememberMikaLogoPainter()`**

- [ ] **Step 3: Compile**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/ui/components/Logo.kt app/src/main/java/com/wangzan101/mika/chat/ui/AppNebula.kt app/src/main/java/com/wangzan101/mika/setup/ui/WelcomeScreen.kt
git commit -m "自定义 logo：App 内与悬浮胶囊跟着换"
```

### Task 3: Settings entry point and real-device verification

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/LanguageScreen.kt` (after the background image group)
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/SettingsFocusKey.kt` (add `LOGO`)
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/SettingsSearchIndex.kt` (add an entry modelled on the `BACKGROUND_SKIN` one)
- Modify: the 13 `app/src/main/res/values*/strings_settings.xml` files

**Interfaces:**
- Consumes: Task 1's `LogoImage.import/clear`, `FeatureFlags.logoVersionChanges()`; Task 2's `MikaLogo`.

- [ ] **Step 1: Add the strings (Chinese source text; English and the other languages translated by meaning, Traditional Chinese corresponding to Simplified)**

| Key | Simplified Chinese |
|---|---|
| `logo_group` | Logo |
| `logo_pick` | "从相册选一张" (Pick one from the gallery) |
| `logo_change` | "换一张" (Change it) |
| `logo_reset` | "恢复默认 logo" (Use the default logo) |
| `logo_failed` | "这张图片读不出来" (This image can't be read) |
| `logo_about` | "悬浮胶囊和 App 里的 logo 会换成这张图，桌面图标不变。" (The floating capsule and the logo inside the app use this image. The home screen icon stays the same.) |

- [ ] **Step 2: Add a "Logo" group in `LanguageScreen`**

One row: `logo_pick` if never changed, `logo_change` if changed, with a `MikaLogo(28.dp)` preview at the end of the row; when changed, add another row `logo_reset` that calls `LogoImage.clear`; below the group, `FooterNote(logo_about)`. Pick the image with `PickVisualMedia.ImageOnly`; when `import` returns false, Toast `logo_failed`. Add `focusHighlightTarget(SettingsFocusKey.LOGO)` to the group.

- [ ] **Step 3: Run the string and settings tests**

Run: `./gradlew :app:testDebugUnitTest --tests '*StringResourcesTest' --tests '*Settings*'`
Expected: PASS

- [ ] **Step 4: Real-device verification**

Install on the test phone: pick a full-size camera photo (portrait) → the settings preview, the sidebar, the empty-chat nebula and the floating capsule all switch to the new image, centred and square; restore the default while the capsule is open → it switches back immediately; the About page always shows the original logo; after deleting `files/logo/logo.webp` with `adb shell run-as` and re-entering → the default logo is shown.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/settings/ui app/src/main/res
git commit -m "自定义 logo：语言与外观里可选图、恢复默认"
```

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
