# Custom logo (step one: inside the app and the floating window)

## Intent

Mika's logo is currently hard-coded. Let users replace it with an image they like, going from simple to complex: this step covers only the inside of the app and the floating capsule; the home screen icon and the app name come later.

## Goals / not doing

- Goal: in settings the user picks an image from the photo gallery, and the places inside the app that use the Mika mark, plus the floating capsule, switch to that image immediately; the default can be restored.
- Not doing: the home screen icon (Android does not allow switching it to an arbitrary image at runtime; later we will choose between two routes, "a few preset icons" and "pinned shortcuts"), the small notification bar icon (the system requires a monochrome silhouette), the app name. A nickname already exists, under Persona > Nickname; making UI text follow the nickname is follow-up work.
- Not doing: a screen for manual drag-to-crop.

## Approach

Copy the path taken by "Background image" (`ui/theme/SkinImage.kt`); there is no other suitable approach:

- **Entry point**: Settings > Language & appearance, add a "Logo" group below Background image. When it has never been changed, one row "Choose from photos"; after it has been changed, "Choose another image" and "Use the default logo", with a small preview.
- **Picking and storage**: pick from the system photo picker (`PickVisualMedia.ImageOnly`), center-crop to a square, scale down to 512px, re-encode and store as `files/logo/logo.webp` (without EXIF). If the image can't be read, show a failure message and leave the existing one untouched.
- **Version and refresh**: `FeatureFlags` stores a logo version number (0 = default) and provides a change flow; a successful import bumps to a new version, restoring the default sets it to 0 and deletes the file. The UI re-reads the image when the version number changes; the floating capsule runs in the same process and refreshes immediately.
- **Places that switch along with it**: the logo component in `ui/components/Logo.kt` (the capsule, the capsule card, the sidebar and the Personal Assistant page all go through it), the center of the nebula in an empty conversation (`chat/ui/AppNebula.kt`), the welcome page (`setup/ui/WelcomeScreen.kt`). If there is a custom image it is used; otherwise the original image `app/src/main/res/drawable-nodpi/mika_launcher_art.png`.
- **Keep the original logo**: the About page (`about/ui/AboutScreen.kt`) always uses the original logo, as the user asked.

## Tests

Write only the few that prove it works: after import the new image is read, after restoring the default it goes back to the original image. On a real device, take a look at whether the floating capsule switched.

## Left to the implementation

The exact style of the preview, the string wording (in each language), how the decoded image is cached (follow `SkinImage`'s single in-process cache).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
