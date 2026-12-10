# MCP service catalog and guided connection Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let the user pick a service from a complete built-in MCP catalog and connect it by only authorizing or filling in the required fields, while keeping full custom connection setup.

**Architecture:** Describe connections and dynamic forms with versioned, secret-free preset data; parsing, template resolution and validation live in pure Kotlin core, while credentials and connection orchestration stay in the App's `McpServerStore`. Presets and custom configurations end up sharing the existing MCP client, Agent tool assembly and task resource lifecycle; stdio gains an explicit environment and confirmed package installation.

**Tech Stack:** Kotlin, kotlinx.serialization, OkHttp, Compose, the existing Linux sandbox, JUnit/MockWebServer, a local HTML prototype.

**Spec:** `docs/design/specs/2026-11-22-mcp-service-catalog-design.md`

## Global Constraints

- The first version ships the complete catalog directly, targeting 200–300 usable preset entries; the launch is not staged in batches of services, and no service-specific Kotlin branch is written for any single service.
- Remote presets use only the service's official endpoints; stdio only accepts packages that are official or whose source is verifiable and that have been reviewed; community-hosted proxies only go through user custom setup.
- All secrets are stored encrypted; secrets must never enter the catalog, ordinary configuration, URLs, argv or logs.
- Before a stdio package is downloaded, show the package name, source and version; install and cache it uniformly only after the user explicitly confirms; never download silently.
- Support multiple secrets and multiple ordinary required fields; the UI only shows the items declared by the current preset.
- The tool list and schemas are discovered only from the real MCP connection and are not written into presets.
- Presets and custom services reuse the existing task connection budget, failure isolation and `ResourceScope` cleanup.
- New UI is first built as a local HTML prototype and confirmed by the user before the App UI is changed.
- All new user-visible strings cover every UI language the project currently has; proper names of services need not be translated.
- Do not modify inbound `McpRpc`, `McpTaskTools` or the computer connection permission policy; do not change the version number outside a release.

## Review Focus

- A malicious or corrupted preset tries to write secrets into a URL/argv, override reserved headers or send to a non-official address: parsing and the resolver must reject it, see Task 2's `rejectsSecretExfiltrationAndUnsupportedTargets`.
- Multi-secret configurations must not get mixed up between services or leave leftovers after editing, backup, restore and deletion: see Task 3's `fieldSecretsRoundTripMigrateBackupAndDelete`.
- When the user cancels installation, the sandbox is offline, the package version changes or installation is interrupted, the package must not be executed: see Task 6's `installRequiresMatchingConsentAndNeverRunsAfterCancellation`.
- Presets after an App upgrade must not silently change the secret destination of existing services: see Task 4's `existingPresetConfigKeepsConnectionSnapshotAfterCatalogUpdate`.
- A single bad catalog entry, a single service timing out or a failed handshake must not affect other entries and tasks: see the isolation/regression tests of Task 2, Task 4 and Task 10.

---

### Task 1: Local UI prototype and confirmation gate

**Files:**
- Create: `docs/design/prototypes/2026-11-22-mcp-service-catalog.html`

**Interfaces:**
- Produces: User-confirmed page layouts for the MCP home, catalog, details/connect, success, failure, management and custom pages; Tasks 8–9 only implement the confirmed prototype.

- [ ] **Step 1: Build a single-file, clickable local HTML prototype**

Cover narrow phone screens and wide desktop screens; use the existing App's light/dark semantics, and include: empty/non-empty home, a searchable and categorized catalog, OAuth, multiple secrets and ordinary fields, no authentication, connecting/cancel, number of tools on success, recoverable failure, stdio package confirmation, management, and advanced custom setup. All data uses clearly fictional examples and makes no network requests.

- [ ] **Step 2: Check the prototype locally**

Run: Open the HTML above in a browser, click through every flow one by one, and check that there is no horizontal scrolling on narrow screens, keyboard focus, dark and light themes, and long copy.
Expected: All states are reachable, preset flows never show URL/transport, and the custom entry point is always present.

- [ ] **Step 3: Ask the user to confirm the prototype**

Show the prototype and explicitly wait for confirmation. Until it is confirmed, the App UI changes of Tasks 8–9 must not be carried out; the later pure-logic code can be reviewed first, but when this plan is executed in order, stop here.

- [ ] **Step 4: Commit**

```bash
git add docs/design/specs/2026-11-22-mcp-service-catalog-design.md docs/design/plans/2026-11-22-mcp-service-catalog.md docs/design/prototypes/2026-11-22-mcp-service-catalog.html
git commit -m "docs: design and prototype guided MCP service connections"
```

### Task 2: Versioned preset model, catalog parsing and safe template resolution

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/cap/mcp/McpPreset.kt`
- Create: `core/src/test/kotlin/com/wangzan101/mika/core/cap/mcp/McpPresetTest.kt`

**Interfaces:**
- Produces:
  - `data class McpCatalog(val formatVersion: Int, val presets: List<McpPreset>)`; `McpCatalog.Empty`.
  - `data class McpPreset(val id: String, val name: String, val summary: McpCopy, val category: String, val transport: String, val auth: String, val endpoint: String, val command: List<String>, val fields: List<McpPresetField>, val packageSpec: McpPackageSpec?, val officialSource: String)`.
  - `data class McpPresetField(val id: String, val label: McpCopy, val secret: Boolean, val required: Boolean, val help: McpCopy?)`.
  - `data class McpCopy(val values: Map<String, String>) { fun resolve(languageTag: String): String }`.
  - `data class McpPackageSpec(val ecosystem: String, val name: String, val version: String, val source: String)`.
  - `data class ResolvedMcpPreset(val url: String, val argv: List<String>, val headers: Map<String, String>, val environment: Map<String, String>, val auth: String)`.
  - `object McpCatalogParser { fun parse(text: String): McpCatalog }`.
  - `class McpPresetResolver { fun resolve(preset: McpPreset, values: Map<String, String>): ResolvedMcpPreset }`.

- [ ] **Step 1: Write failing parser/resolver tests**

Test `parsesLocalizedCatalogAndResolvesOnlyDeclaredFields`: two presets, multilingual copy, multiple secret/ordinary fields, fixed argv and template values produce deterministic output.
Test `rejectsSecretExfiltrationAndUnsupportedTargets`: duplicate IDs/field IDs, secrets going into a URL or argv, unknown transport/auth/target, an empty official source, and an unpinned package version all fail.
Test `rejectsMalformedCatalogWithoutPartialSuccess`: a catalog-level format error fails as a whole; per-entry isolation during the later asset loading is covered by Task 7.
Test `copyResolvesExactLanguageThenBaseThenDefault`: only tests language fallback; Task 7 requires the production assets to have no missing translations.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :core:test --tests 'com.wangzan101.mika.core.cap.mcp.McpPresetTest'`
Expected: FAIL, the types do not exist.

- [ ] **Step 3: Implement the catalog model, parser and resolver**

Use `kotlinx.serialization`; preset JSON only stores declarative templates. The resolver applies target-aware validation/encoding to ordinary fields, and only allows secrets in Bearer, secret headers and env; secrets are forbidden from entering URLs/argv. OAuth and no-authentication presets must not require secret fields.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :core:test --tests 'com.wangzan101.mika.core.cap.mcp.McpPresetTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/cap/mcp/McpPreset.kt core/src/test/kotlin/com/wangzan101/mika/core/cap/mcp/McpPresetTest.kt
git commit -m "feat(mcp): add validated service preset templates"
```

### Task 3: Multi-field configuration, encrypted secrets and legacy configuration compatibility

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/settings/McpFieldSecrets.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt`
- Modify: `app/src/test/java/com/wangzan101/mika/settings/McpServerStoreTest.kt`
- Modify: `app/src/test/java/com/wangzan101/mika/backup/BackupEngineTest.kt`

**Interfaces:**
- Consumes: Task 2's `McpPreset` / `McpPresetField`.
- Produces:
  - `McpServerConfig` gains `presetId: String? = null`, `presetSnapshot: McpPreset? = null`, `fieldValues: Map<String, String> = emptyMap()`; the snapshot contains no secrets, and the latter contains only non-secret values.
  - `class McpFieldSecrets { fun get(configId: String, fieldId: String): String?; fun set(configId: String, fieldId: String, value: String?); fun all(configId: String): Map<String, String>; fun clear(configId: String) }`, reusing `mcp-server-secrets.bin`.
  - The store keeps the existing `token(id)` / `setToken` / OAuth API, and adds `secret(configId, fieldId)`, `setSecret(...)`, `secrets(configId)`.

- [ ] **Step 1: Write failing storage and migration tests**

Test `fieldSecretsRoundTripMigrateBackupAndDelete`: two secrets on the same service, and two services that do not mix each other's secrets; legacy Bearer and OAuth keys are readable; deletion only clears the target service; after backup and restore the secrets are usable and the ordinary JSON contains no secrets.
Test `legacyCustomConfigLoadsWithoutPresetFields`: the transport/token/OAuth/allowlist behavior of legacy JSON is completely unchanged.
Test `presetConfigRejectsSecretInPlainFieldValues`: when a preset field is declared secret, writing it into `fieldValues` is rejected.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.settings.McpServerStoreTest' --tests 'com.wangzan101.mika.backup.BackupEngineTest'`
Expected: FAIL, the new fields/methods do not exist.

- [ ] **Step 3: Implement scoped field secrets and compatible config**

Use namespaced keys in the existing encrypted JSON, without migrating or breaking the legacy token/OAuth keys; all write operations keep using atomic replacement. Whether a preset field exists is validated by the catalog, and plaintext secrets only pass through `McpFieldSecrets`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.settings.McpServerStoreTest' --tests 'com.wangzan101.mika.backup.BackupEngineTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/settings/McpFieldSecrets.kt app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt app/src/test/java/com/wangzan101/mika/settings/McpServerStoreTest.kt app/src/test/java/com/wangzan101/mika/backup/BackupEngineTest.kt
git commit -m "feat(mcp): store multiple preset credentials securely"
```

### Task 4: Unified orchestration from presets to HTTP/OAuth connections

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt`
- Modify: `app/src/test/java/com/wangzan101/mika/settings/McpServerStoreTest.kt`
- Create: `app/src/test/java/com/wangzan101/mika/settings/McpPresetConnectionTest.kt`

**Interfaces:**
- Consumes: Task 2's catalog/resolver; Task 3's configuration and secret APIs.
- Produces:
  - `McpServerStore.catalog: McpCatalog` constructor parameter, defaulting to `McpCatalog.Empty`.
  - `fun presetConfig(presetId: String, values: Map<String, String>): Result<McpServerConfig>`.
  - `suspend fun connectPreset(presetId: String, values: Map<String, String>, secrets: Map<String, String>): Result<McpTestResult>`; after saving the configuration/secrets it goes through the existing `test`, and on failure keeps the configuration disabled.
  - The existing `connectionsFor`, `open` and `authorize` produce the same endpoint for presets and custom configurations.

- [ ] **Step 1: Write failing HTTP/OAuth tests**

Test `presetHttpUsesResolvedUrlHeadersAndBearer`: MockWebServer verifies the URL, multiple secret headers, ordinary headers and the existing initialize/tools/list.
Test `presetOAuthReusesDiscoveryPkceRefreshAndEncryptedStorage`: uses the existing OAuth test doubles, with no new service-specific branches.
Test `failedPresetTestLeavesDisabledEditableConfig`: a failed connection does not enter the healthy success state and produces no task connection.
Test `existingPresetConfigKeepsConnectionSnapshotAfterCatalogUpdate`: the saved URL, auth destination and argv snapshot do not change when the catalog object is replaced; only newly created configurations use the new template.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.settings.McpPresetConnectionTest'`
Expected: FAIL, the preset entry point is not wired up.

- [ ] **Step 3: Implement preset resolution in the existing store**

`McpServerStore` receives a catalog injected by the caller; tests inject a temporary catalog directly, and App asset loading is wired up in Task 7. Custom configurations keep using the original fields; preset configurations use the saved secret-free snapshot and the current secrets. All HTTP safety validation, redirect blocking, OAuth endpoint checks and the task lifecycle reuse the existing implementation.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.settings.McpPresetConnectionTest' --tests 'com.wangzan101.mika.settings.McpServerStoreTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt app/src/test/java/com/wangzan101/mika/settings/McpServerStoreTest.kt app/src/test/java/com/wangzan101/mika/settings/McpPresetConnectionTest.kt
git commit -m "feat(mcp): connect presets through existing client paths"
```

### Task 5: Explicit secret environment for stdio

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/cap/mcp/StdioMcpClient.kt`
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxPort.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/cap/sandbox/AndroidSandbox.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/cap/sandbox/ProcRunner.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/MikaApp.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt`
- Modify: `core/src/test/kotlin/com/wangzan101/mika/core/cap/mcp/StdioMcpClientTest.kt`
- Modify: `app/src/test/java/com/wangzan101/mika/cap/sandbox/SandboxUsageConcurrencyTest.kt`

**Interfaces:**
- Produces: `McpStdioLauncher.launch(workspace: String, argv: List<String>, environment: Map<String, String>)`; `SandboxPort.openProcess(..., environment: Map<String, String> = emptyMap())`. Existing callers use the default empty environment.

- [ ] **Step 1: Write failing environment tests**

Test `stdioPassesOnlyResolvedEnvironment`: two secrets and one ordinary env reach the launcher, and argv contains no secrets.
Test `sandboxProcessEnvironmentUsesExplicitAllowlist`: only the resolved environment is appended, nothing is inherited from model providers, the App or the host environment; basic entries such as PATH/HOME/TZ are kept.
Test `legacyStdioConfigStillLaunchesWithNoExtraEnvironment`: legacy custom configuration behavior is unchanged.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :core:test --tests 'com.wangzan101.mika.core.cap.mcp.StdioMcpClientTest'`
Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.cap.sandbox.SandboxUsageConcurrencyTest'`
Expected: FAIL, the environment parameter does not exist.

- [ ] **Step 3: Thread explicit environment through launcher and sandbox**

Keep argv bypassing the shell, and keep the process-tree lease and close semantics; environment keys only allow `[A-Za-z_][A-Za-z0-9_]*`, and values are never written to logs.

- [ ] **Step 4: Run tests to verify they pass**

Run: Same as Step 2.
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add core/src/main/kotlin/com/wangzan101/mika/core/cap/mcp/StdioMcpClient.kt core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxPort.kt app/src/main/java/com/wangzan101/mika/cap/sandbox/AndroidSandbox.kt app/src/main/java/com/wangzan101/mika/cap/sandbox/ProcRunner.kt app/src/main/java/com/wangzan101/mika/MikaApp.kt app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt core/src/test/kotlin/com/wangzan101/mika/core/cap/mcp/StdioMcpClientTest.kt app/src/test/java/com/wangzan101/mika/cap/sandbox/SandboxUsageConcurrencyTest.kt
git commit -m "feat(mcp): pass explicit secrets to sandbox stdio"
```

### Task 6: Confirmed stdio package installation and workspace cache

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/mcp/McpPackageManager.kt`
- Create: `app/src/main/java/com/wangzan101/mika/mcp/McpPackageConsent.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/MikaApp.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt`
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxPackages.kt`
- Modify: `tools/sandbox/build-runtime.py`
- Modify: `app/src/main/assets/runtime/rootfs.tar.xz` and `app/src/main/assets/runtime/packages.json` (generated by the existing build script; the binaries are not edited by hand)
- Create: `app/src/test/java/com/wangzan101/mika/mcp/McpPackageManagerTest.kt`

**Interfaces:**
- Consumes: `McpPackageSpec`; Task 5's stdio environment.
- Produces:
  - `interface McpPackageProvisioner { suspend fun prepare(workspace: String, spec: McpPackageSpec, confirmed: Boolean): List<String> }`, which returns the argv prefix after installation and does not run the MCP service itself.
  - `class McpPackageConsent { fun accepted(spec: McpPackageSpec): Boolean; fun accept(spec: McpPackageSpec); fun clear() }`; consent is bound to package name + exact version + source.
  - When a preset includes a package that is not yet cached, the store requires explicit confirmation; during a task, a new version must not be downloaded without new confirmation.

- [ ] **Step 1: Write failing provisioning tests**

Test `installRequiresMatchingConsentAndNeverRunsAfterCancellation`: not confirmed, cancelled, or a changed source or version all result in no installation/no launch; after the exact version is confirmed it can be installed.
Test `installIsPerWorkspaceCachedAndFailureIsRetryable`: within the same workspace and the same transaction it installs only once; an interruption leaves no success marker; another workspace uses the existing consent but an independent cache.
Test `networkOffAndUnsupportedPackageFailWithGuidance`: when offline, or when a package needs a native build/install script, a clear error is returned, without silently working around it.
Test `nodeAndPythonPackagesResolvePinnedArgvWithoutSecrets`: package name@exact version produces a deterministic argv, and secrets only go through Task 5's environment.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.mcp.McpPackageManagerTest'`
Expected: FAIL, the provisioner does not exist.

- [ ] **Step 3: Implement pinned package provisioning**

Reuse `SandboxPort.run` and the tree lock; Node uses the exact version with `--ignore-scripts --no-audit --no-fund`, Python uses the exact version with `--only-binary=:all:`. Install into a controlled cache in the workspace, writing the success marker atomically; packages that must run install scripts or native builds are not supported. Add the Node package manager to the existing runtime build manifest, rebuild the assets with the project's established process, and record the verification output.

- [ ] **Step 4: Run tests and runtime asset checks**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.mcp.McpPackageManagerTest' --tests 'com.wangzan101.mika.cap.sandbox.BundledRuntimeTest'`
Expected: PASS; the version of the generated assets matches the package manifest.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/mcp/McpPackageManager.kt app/src/main/java/com/wangzan101/mika/mcp/McpPackageConsent.kt app/src/main/java/com/wangzan101/mika/MikaApp.kt app/src/main/java/com/wangzan101/mika/settings/McpServerStore.kt core/src/main/kotlin/com/wangzan101/mika/core/cap/sandbox/SandboxPackages.kt tools/sandbox/build-runtime.py app/src/main/assets/runtime/rootfs.tar.xz app/src/main/assets/runtime/packages.json app/src/test/java/com/wangzan101/mika/mcp/McpPackageManagerTest.kt
git commit -m "feat(mcp): provision confirmed stdio packages in sandbox"
```

### Task 7: Complete built-in catalog, all languages and a batch verification tool

**Files:**
- Create: `app/src/main/assets/mcp/catalog.json`
- Create: `app/src/main/java/com/wangzan101/mika/settings/McpCatalogAssets.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/MikaApp.kt`
- Create: `app/src/test/java/com/wangzan101/mika/settings/McpCatalogAssetsTest.kt`
- Create: `tools/mcp/check_catalog.py`
- Create: `tools/mcp/tests/test_check_catalog.py`

**Interfaces:**
- Consumes: Task 2's parser/model; Task 4's `McpServerStore.catalog`.
- Produces: `McpCatalogAssets.load(context: Context): McpCatalog`; a single corrupted entry is logged and skipped without blocking the other entries. The catalog verification tool outputs a structured JSON report and does not write back to the catalog or fake a verification status.

- [ ] **Step 1: Write failing catalog tests**

Test `bundledCatalogHasAtLeast200UniqueUsablePresets`: the production asset has at least 200 entries, not counting corrupted entries.
Test `everyPresetHasAllLocaleCopyAndValidOfficialSource`: all descriptions/field labels cover the existing UI languages; remote entries have evidence of an official source; stdio packages have a source and an exact version.
Test `catalogLoaderSkipsOnlyMalformedEntries`: bad entries do not affect good entries.
Test `checkerSeparatesVerifiedUnreachableAndUnsupported`: the classification of secret-free initialize/tools/list results is truthful, and a network failure is never recorded as verified.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.settings.McpCatalogAssetsTest' && python3 -I -m unittest discover -s tools/mcp/tests -p 'test_check_catalog.py' -v`
Expected: FAIL, the production catalog and tool do not exist.

- [ ] **Step 3: Populate and validate the complete catalog**

Compile 200–300 common services in bulk; remote endpoints accept only official ones, and stdio packages have their publisher/source and exact version verified; all copy is written in-house and covers every UI language. Use generic categories and generic icons, and do not copy external descriptions. `McpCatalogAssets` loads the asset, and `MikaApp` injects the catalog into `McpServerStore`. The verification tool only sends secret-free protocol requests and outputs the results as a separate report; entries that were not actually verified are marked unverified, never misreported.

- [ ] **Step 4: Run tests and the offline/online checks**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.settings.McpCatalogAssetsTest' && python3 -I -m unittest discover -s tools/mcp/tests -p 'test_check_catalog.py' -v`
Expected: PASS.
Run: `python3 -I tools/mcp/check_catalog.py app/src/main/assets/mcp/catalog.json --output <temporary report path>`.
Expected: The report distinguishes verified/unreachable/unsupported per entry; failed entries have a real reason and do not block other entries.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/assets/mcp/catalog.json app/src/main/java/com/wangzan101/mika/settings/McpCatalogAssets.kt app/src/main/java/com/wangzan101/mika/MikaApp.kt app/src/test/java/com/wangzan101/mika/settings/McpCatalogAssetsTest.kt tools/mcp/check_catalog.py tools/mcp/tests/test_check_catalog.py
git commit -m "feat(mcp): bundle the complete guided service catalog"
```

### Task 8: Catalog browsing and guided connection UI

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpCatalogScreen.kt`
- Create: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpConnectScreen.kt`
- Create: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpConnectorState.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpServersScreen.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/settings/ui/SettingsScreen.kt`
- Modify: `app/src/main/res/values*/strings_settings.xml` and, where needed, `strings_mcp.xml`
- Create: `app/src/test/java/com/wangzan101/mika/mcp/ui/McpConnectorStateTest.kt`
- Modify: `app/src/androidTest/java/com/wangzan101/mika/settings/ui/SettingsScreenTest.kt`

**Interfaces:**
- Consumes: Task 1's confirmed prototype; Task 4/6's connection and confirmation APIs; Task 7's catalog.
- Produces: `McpConnectorState` state flow and actions: `openPreset(id)`, `updateField(id,value)`, `authorize(openBrowser)`, `confirmPackage()`, `connect()`, `cancel()`, `retry()`. The UI never assembles URLs/headers/argv itself.

- [ ] **Step 1: Write failing state and UI tests**

State tests cover: selecting a preset loads only the declared fields, multiple secret inputs, automatic testing after the OAuth callback, enabling only after a successful connection, keeping inputs on failure, no download on cancel, and re-confirmation required when the confirmed stdio package version does not match.
UI tests cover: entering the catalog from the empty state, search/categories, no URL/transport on the preset page, the custom entry point being visible, number of tools on success, retry after failure, and going back without losing uncommitted non-secret input.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.mcp.ui.McpConnectorStateTest' :app:compileDebugAndroidTestKotlin`
Expected: FAIL, the state machine and pages do not exist.

- [ ] **Step 3: Implement the approved prototype with existing Compose components**

The home page keeps the list of added services; the catalog supports search and categories; details/connect/success/failure follow the prototype. All asynchronous actions are cancellable, and secrets never enter `rememberSaveable`, screenshot state or logs; every new/replaced string is synced to all languages.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.mcp.ui.McpConnectorStateTest' :app:assembleDebugAndroidTest -PdevInstall`
Expected: PASS/build succeeds; the completeness test for new strings passes.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/ui app/src/main/java/com/wangzan101/mika/settings/ui/SettingsScreen.kt app/src/main/res app/src/test/java/com/wangzan101/mika/mcp/ui/McpConnectorStateTest.kt app/src/androidTest/java/com/wangzan101/mika/settings/ui/SettingsScreenTest.kt
git commit -m "feat(mcp): add guided service catalog connections"
```

### Task 9: Service management and full custom setup pages

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpServerManageScreen.kt`
- Create: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpCustomServerScreen.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpServersScreen.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpConnectorState.kt`
- Modify: `app/src/main/res/values*/strings_settings.xml`
- Modify: `app/src/test/java/com/wangzan101/mika/mcp/ui/McpConnectorStateTest.kt`
- Modify: `app/src/androidTest/java/com/wangzan101/mika/settings/ui/SettingsScreenTest.kt`

**Interfaces:**
- Produces: Management actions `test`, `setEnabled`, `reauthorize`, `replaceSecrets`, `delete`; custom setup still produces the original `McpServerConfig` and supports all existing advanced fields.

- [ ] **Step 1: Write failing management/custom tests**

Cover: viewing the real tools, enabling/disabling, retesting, OAuth re-authorization, replacing only the selected secrets, and deletion clearing all secrets; custom HTTP/SSE/stdio, Bearer/OAuth, secret request headers, stdio secret environment, multiple request headers, allowlist, local HTTP, trust annotations and advanced numeric values are all configurable; advanced items are folded by default.

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.mcp.ui.McpConnectorStateTest' :app:compileDebugAndroidTestKotlin`
Expected: FAIL, the management/custom pages are not done.

- [ ] **Step 3: Implement management and custom flows**

Reuse components according to the confirmed prototype; custom and preset share the store. The deletion copy does not falsely claim to revoke third-party authorization; legacy custom configurations are editable and lose no fields.

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests 'com.wangzan101.mika.mcp.ui.McpConnectorStateTest' :app:assembleDebugAndroidTest -PdevInstall`
Expected: PASS/build succeeds.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/ui app/src/main/res app/src/test/java/com/wangzan101/mika/mcp/ui/McpConnectorStateTest.kt app/src/androidTest/java/com/wangzan101/mika/settings/ui/SettingsScreenTest.kt
git commit -m "feat(mcp): complete service management and custom setup"
```

### Task 10: End-to-end regression, real services and real-device acceptance

**Files:**
- Modify only if a reproduced defect requires it; otherwise no new files.

**Interfaces:**
- Consumes: All preceding tasks.
- Produces: Test evidence, a real-service compatibility report and real-device acceptance results; unverified items are never reported as passed.

- [ ] **Step 1: Run JVM and catalog regression**

Run: `./gradlew :core:test :app:testDebugUnitTest`
Run: `python3 -I -m unittest discover -s tools/mcp/tests -v`
Expected: PASS; if a known flake sensitive to local load appears, record the raw output and judge it by the project's established convention, without hiding it.

- [ ] **Step 2: Run protocol, backup and UI build checks**

Run: `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -PdevInstall`
Expected: Build succeeds; no regressions in legacy custom MCP, backup and restore, or inbound tests.

- [ ] **Step 3: Verify representative real services without private user data**

Use dedicated test accounts/keys to cover OAuth, single/multiple secrets, extra ordinary fields, no authentication, Node stdio and Python stdio; cover wrong keys, cancelled authorization, refresh, offline, pagination and large results. Compare the real results against the Task 7 report; for failures, fix only generic root causes and write no service-specific special cases.

- [ ] **Step 4: Run phone smoke tests**

Verify on a real device: catalog search, the OAuth round trip, API key, multiple fields, stdio confirm/cancel/cache, real calls during a task, process cleanup when the task ends, backup and restore, landscape/portrait and dark/light, RTL and at least one CJK language. Use the project's agreed core smoke subset, and do not run the full suite of about 6 hours.

- [ ] **Step 5: Final review and commit**

Check that the git diff contains no secrets, temporary reports or test accounts; confirm that every plan item and acceptance result is recorded truthfully. If there are finishing fixes, commit:

```bash
git add <verified-changed-files>
git commit -m "test(mcp): verify guided catalog connections"
```

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
