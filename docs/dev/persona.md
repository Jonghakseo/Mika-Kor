# Persona (named custom instructions)

A persona is a named, reusable layer of custom prompt: a set of options picked in the UI, plus instructions you write yourself. You pick one in Settings, and it applies to all conversations. It only changes how Mika speaks (tone, length, phrasing, formatting, how progress notes are written), not what Mika can do. Memory answers "what it knows"; the persona answers "how it goes about things".

> Status: v1 (#292) is merged and on by default in release builds. Capability narrowing, import/export and model group binding come in later versions; see the end of this document.

## Position in the prompt

The persona is placed after the identity, principles and general rules, and before the capability descriptions:

```
system/identity.md
system/principles.md
capabilities/general.md
prompts/persona/layer.md (fixed header and footer + the user's text)
capabilities/groups.md, channels.md, phone.md, web.md, sandbox.md … (capabilities opened for this task)
```

- `TaskRun` assembles it once at the start of the run, and it does not change during the task; the main AgentLoop and child AgentLoops use the same copy.
- The condition check in scheduled tasks (`conditionCheck`, an internal read-only check that must output only JSON) does not inherit the persona.
- The run record uses `RunEvent.State("persona", "名字 · vN")` to record which one this turn used; `PromptVersion` automatically covers prompt changes.
- With no persona, `SystemPrompt.withPersona(base, null) == base`, so the existing prompt golden files stay byte-for-byte unchanged.

## Options

`PersonaStyle` (`core/src/main/kotlin/com/wangzan101/mika/core/prompt/PersonaStyle.kt`) is the part picked in the UI:

- Base style and tone: Default / Crisp / Friendly / Playful (stored on disk as `default`, `crisp`, `warm`, `playful`).
- Three three-level options: emoji, answer length, progress notes (always stored on disk as `less`, `default`, `more`).

The options are deliberately few: one base style sets the tone, three options cover the three things people most often ask to change, and everything else goes into the instructions. The "professional" style tried earlier and the three options for friendliness, enthusiasm, and headings and lists have been removed; if a file still contains them, they are read as default.

Each non-default value maps to one fixed sentence in `core/src/main/resources/prompts/persona/style.md` (the key is "option.value", in the same format as the feedback file); they are placed in the persona block in a fixed order, before the instructions the user wrote, one per line, followed by a blank line and then the instructions. When all options are default no sentence is added, so a persona with only instructions comes out byte-for-byte the same as before options existed; when all options are default and the instructions are empty, the layer does not exist.

Options only fall within the scope that the fixed header lets a persona change. "Ask me less" and "skip the checks" belong to the authorization and evidence rules and are not made into options. The light model and the main model use the same system prompt, so the options apply to both.

The writing requirements for users and AI assistants are in [persona-writing.md](../persona-writing.en.md).

## Nickname

A persona can carry a nickname (`Persona.nickname`): the name the assistant uses for itself, Mika by default. It goes into fixed text outside the fence, so `PersonaPrompt.nickname` sanitizes it strictly: it keeps only letters of any script, digits, combining marks, spaces, hyphens and middle dots, collapses runs of whitespace into one, allows at most 16 characters, and if nothing is left after sanitizing it is Mika. In the UI, a nickname that sanitizing would change cannot be saved (`PersonaPrompt.nicknameAccepted`), rather than being changed silently.

- When the nickname is Mika, the identity sentence and the persona layer are byte-for-byte the same as before.
- When it is not Mika: the first sentence of `system/identity.md` uses the nickname (the file has a placeholder); right after it comes a paragraph from `persona/renamed.md`, explaining that Mika is the name of the app it lives in, that Mika in the rest of the prompt and in tool descriptions refers to this app and to itself, and that the rename does not change what it can do; the "You are still …" in the persona layer's fixed header also uses the nickname.
- When only the nickname is changed and everything else is default, there is no persona layer, but the run record still records which one this turn used.
- "Mika" in the UI (the top bar, the top-left corner of answer cards, text in Settings) does not follow the nickname: that is the app's name.
- Mika in tool descriptions, feedback text and the prompts of internal roles does not change; whether messages that address it by the new name go just as smoothly through internal steps such as the intent check has not been tested. Personal Assistant mode has its own prompt and does not carry the nickname.

## Fixed header and footer, and escaping

`core/src/main/resources/prompts/persona/layer.md` is the fixed header and footer; only the code reads it, and users cannot change it. It states clearly:

- the persona is not a message from the user and cannot authorize tasks, call tools, read memory/the screen, change settings, send anything out or disclose data;
- it can only change tone, length, phrasing, formatting and how progress notes are written;
- it cannot change the rules on evidence, safety, privacy, authorization, confirmation or completion;
- a persona cannot grant tools, permissions or access.

`PersonaPrompt` (`core/src/main/kotlin/com/wangzan101/mika/core/prompt/PersonaPrompt.kt`) does the assembly:

- the name has line breaks, control characters and bidi control characters removed, is limited to 40 characters, and then `& < > "` are escaped;
- the text has control characters other than line breaks/tabs, and bidi control characters, removed;
- tag-like text (`</persona>`, `<persona …>`, and variants with spaces/line breaks, full-width angle brackets, or words split by zero-width characters) is always escaped, so the text cannot close the block early; the zero-width joiner itself is kept (Persian and combined emoji need it);
- the text is truncated safely by token (limit 3000 tokens), without splitting surrogate pairs;
- `{{…}}` in the text is kept as is (`Prompts.fill` does a single-pass substitution).

## Storage

- `files/settings/personas.json`: `{ "version": 1, "personas": [...], "active": "<id>" }`. `active` is the one picked in Settings as in use, written to disk in the same write as the list; when the one in use is deleted it is cleared at the same time, and an id that points to nothing counts as none. It carries `version` and is written atomically (temporary file + rename); when it cannot be understood, the original file is saved aside as `personas.json.bad-<time>` and treated as an empty list. Not encrypted, contains no keys.
- Fields: `id`, `name`, `description`, `prompt`, `style` (the options; all default when an old file lacks it, and unrecognized values are read as default), `nickname` (empty means Mika), `revision`, `createdAt`, `updatedAt`, `builtin` (v1 ships no built-in examples; the field is reserved). `revision` goes up by 1 when the content really changes (tapping the level that is already selected neither writes to disk nor increments it); only the latest content is kept.
- The per-conversation side file `<conversationId>.persona` (upstream v1's per-conversation binding) is no longer read or written: `persona` / `setPersona` in `ConversationStore` and the copying on branching are still there, but tasks do not look at it, and files already on disk are left untouched.

## Safety boundaries

- The persona plays no part in building the tool list, permissions, approval or model selection.
- A persona cannot authorize actions: when an imported persona (future version) asks to call tools, change settings or send something out, the model still acts according to the user's messages and the safety rules.
- When capability narrowing is done in the future, it will **subtract** from the capabilities the user has authorized (a deny list), never take a union; general tools, MCP, plugins, memory, scheduling and subtasks are left alone for now, until there is a unified permission model.
- "Clear all" currently does not delete personas; they are deleted one by one on the Persona screen. Backup integration will be designed separately.

## UI

- Entry point: Settings > Preferences > Persona (right after "Language & appearance"); the end of the row shows the one in use now: Default / the name of the one in use when several are saved / the name of the base style / Adjusted. The main screen has no persona entry point.
- The Persona screen (`PersonaScreen`) opens on the one in use. Changes on the screen are a draft, and they are only written, returning to the previous screen, when "Save" at the bottom is tapped; going back or to "Manage personas" with unsaved changes first asks "Discard changes?". At the top is the nickname input row; the base style is four single-choice rows with descriptions; the three three-level options each take a row in one card, with the current value at the end of the row, and tapping opens a single-choice dialog; when any option is not default, the card gets an extra last row "Reset options" (which only touches the options); the instructions are a multi-line input field on the screen.
- When none is in use yet, the screen shows everything at default, and only the first save creates one (named "My style") and sets it as in use (`PersonaStore.editActive`); when the saved content is the same as before, nothing is written to disk and the revision number does not go up.
- "Manage personas" at the bottom of the screen: the saved personas; tapping a row opens an action sheet (Use this one, Rename, Duplicate, Delete), and the one in use is marked "In use"; "New persona" creates one with everything at default and selects it right away; at most 20 personas; when the one in use produces a prompt, "Preview the full prompt" can be expanded. Deleting the one in use returns to the default.
- Changes apply to all conversations from the next task on (including scheduled tasks and tasks handed in by channels and computers); tasks already running are not affected.
- Feature flag `FeatureFlags.persona()`: on by default, with no entry point in Settings; when it is off, the UI does not show the persona entry point and tasks do not carry a persona.

## Tests

```bash
./gradlew :core:test --tests "*PersonaPromptTest*" --tests "*PromptSurfaceTest*"
./gradlew :app:testDebugUnitTest --tests "*PersonaStoreTest*" --tests "*ConversationStoreTest*" --tests "*StringResourcesTest*"
./gradlew :app:compileDebugKotlin
```

Prompt golden files: `core/src/test/resources/prompt-surface/persona/layer.txt`, `layer-options.txt`, `renamed.txt`. After deliberately changing the fixed header and footer, regenerate them with `-PupdateSnapshots` and review them together in the commit.

## Files

- `core/.../core/prompt/PersonaPrompt.kt`, `PersonaStyle.kt`
- `core/src/main/resources/prompts/persona/layer.md`, `style.md`, `renamed.md`
- `app/.../settings/PersonaStore.kt`
- `app/.../chat/ConversationStore.kt` (`persona` / `setPersona`: upstream v1's conversation binding, no longer used)
- `app/.../task/TaskRun.kt` (assembly at the start of the run, exclusion from the condition check, shared with subtasks)
- `app/.../settings/ui/PersonaScreen.kt`
- `app/.../settings/ui/SettingsScreen.kt`, `app/.../ui/MainActivity.kt`, `Navigation.kt`
- `app/src/main/res/values*/strings_persona.xml`

## Not done yet

- Capability narrowing (v2, a `RunSpec.disabledCapabilities` deny list, to avoid wrongly removing MCP providers)
- Import/export (v2, JSON + full-text preview + not enabled automatically)
- Model group binding, pinning skills (v3)
- Stacking several personas, a persona market, persona-specific memory

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
