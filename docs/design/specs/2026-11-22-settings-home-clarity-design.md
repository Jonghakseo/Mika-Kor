# Settings home page simplification design

## Goal and reason

The Settings home page only handles entry-point navigation and showing the current status. Reduce the permanent subtitles that restate the title or list the contents of the detail page, to avoid text wrapping and inflated row heights. The user has already confirmed the home page direction in a local demo.

## Scope

- Only change the entry points on the Settings home page and the "All set" success status card.
- Remove the static subtitles of the 16 entry points on the home page; the success status card no longer shows "Model configured · Phone control available".
- Keep all entry points, groups, icons, tap callbacks, switches, status pills, dynamic trailing values and the version number.
- The problem status card keeps showing the specific problem, the handling instructions and the fix button.

## Non-goals

- Do not change Task running, Advanced or other second- and third-level pages.
- Do not change the shared interface or default style of list rows and status cards.
- Do not delete string resources; the same text may still be used by other pages.
- Do not adjust the navigation structure, font size, spacing, colors or icons.

## Implementation approach

Omit the static subtitle at each list row call site on the home page, rather than hiding subtitles globally. The "All set" status card passes an empty subtitle only when there are no problems; when there are problems it keeps the existing StatusCopy.banner content. This keeps the change limited to the home page and does not affect other callers.

## Verification

Add a Compose test covering all optional home page entry points and asserting that the static subtitles are gone; the existing tests keep verifying dynamic status, navigation, switches and problem-fix hints. Run the targeted `SettingsScreenTest` test on a real device and check the final diff to confirm there are no changes to second- or third-level pages.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
