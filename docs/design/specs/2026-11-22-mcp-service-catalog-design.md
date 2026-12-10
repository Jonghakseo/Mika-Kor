# MCP service catalog and guided setup

Date: 2026-11-22
Status: approved (2026-11-22)

## Intent and why

Mika can already connect to third-party servers as an MCP client, but today the user has to understand and fill in the name, URL, transport, authentication method, command and advanced parameters themselves. The goal is not to rebuild the MCP client, but to provide a complete preset catalog on top of the existing capability: after the user picks a service, they only authorize or fill in an API key and it connects; when there is no preset, a custom server is still possible.

The catalog does not limit the launch scope to a first batch and a second batch. The general setup mechanism is built only once, services are added in bulk as data, and the first version covers as many common services as possible, with a target size of 200–300 usable presets.

## Goals

1. After picking a preset service, the user does not need to fill in a URL, choose a transport or understand the authentication protocol.
2. Support three user actions: tap to authorize, fill in an API key, connect directly without authentication.
3. After a successful connection, automatically read the real tool catalog and enable it by default; on failure, give the reason and an actionable next step.
4. The custom MCP server entry point keeps its full capability, covering services that the catalog does not include or that need to be adjusted by the user.
5. A preset is only a uniform configuration template; no dedicated connection, tool or prompt logic is written for a single service.
6. Added services can be tested, enabled and disabled, re-authorized or given a new key, have their tools viewed, be adjusted and be deleted.

## Non-goals

- Do not change the "Computer connection" direction, where Mika acts as an MCP server.
- Do not rewrite the existing Streamable HTTP, legacy SSE, stdio, OAuth and task tool assembly.
- No online market, ratings, reviews, third-party uploads or forced remote catalog updates.
- No guarantee that third-party services stay online, and the number of presets is not treated as the number verified.
- Do not hard-code tool lists or tool parameters in presets; tools are still discovered live through MCP.
- Do not trust a service's instructions, results or tool risk annotations because the service is built in.

## Anti-goals

- One Kotlin branch, dedicated authentication code or dedicated UI per service.
- Putting an API key into a URL, command, regular configuration or log.
- Showing "Connected" when the user has filled in a key but it has not been verified successfully.
- Laying out advanced fields such as URL, transport, tool allowlist and trust annotations flat on the first screen.
- Silently changing the address or key delivery destination of an existing configuration after a catalog update.
- Blocking the catalog, other services or task start because a single preset has broken.

## Constraints

- Targets generic Android; stdio can still only be started in the Linux sandbox, and environments that do not support it must show the reason and setup/usage guidance.
- Reuse `McpServerStore`, `McpEndpoint`, `McpConnection` and the existing task `ResourceScope` lifecycle.
- All secrets go into encrypted storage; regular presets and user configuration must not store secrets.
- Remote presets only allow the service's official endpoints; community-hosted proxies are not used as secret delivery destinations, though users can still choose them through the custom path. stdio may include official packages or reviewed packages whose source can be verified.
- When a stdio package needs to be downloaded the first time, first show the package name, source and version and have the user explicitly confirm, then download and cache it; no silent download, and pin the version where possible.
- The catalog ships with the app and can be browsed offline; catalog data and descriptions are compiled by us, without copying text from external projects.
- All new user-visible strings cover all of the project's existing UI languages; proper names of services need not be translated, descriptive text must be translated.
- New UI is first provided as a local HTML prototype and only implemented in the app after the user confirms it.
- Develop on a worktree branch, do not touch main; do not change the version number outside a release.

## Options considered

### Only polish the existing configuration dialog

The change is small, but the user still has to understand MCP addresses, transports and authentication rules, so it does not solve the main problem. Not adopted.

### Built-in full catalog + guided authentication + custom catch-all (chosen)

One general preset format carries a large number of services; the preset handles the connection parameters and authentication rules, and the user only completes authorization or fills in a key. The custom path keeps its full capability. The first catalog version ships with the app and does not depend on a remote service.

### Build an online MCP market directly in the first version

It would solve dynamic updates, but it brings in review, caching, signing, supply chain and online availability problems, which go beyond the current goal. Not adopted.

## Product design

### 1. MCP home page

- Added services are still shown on the home page, with connection status, real tool count and an on/off switch.
- The primary action is "Add MCP service".
- The empty state directly offers "Browse service catalog" and "Custom server" instead of only showing an empty explanation card.
- A single broken service does not affect other services; "Test all" is kept.

### 2. Service catalog

- The first version shows the full catalog directly, with search and a small number of generic category filters; no leaderboards or market promotion slots.
- Each item only shows the name, a short description of what it can do, the category and the authentication method.
- No URL, transport, command or tool schema is shown.
- Catalog items have uniform states: available, needs a local environment, temporarily unavailable. Unavailable items can still have their reason viewed and must not silently disappear.
- "Custom MCP server" is always offered at the bottom of the page.

### 3. Preset details and connection

The details page shows what the service can do, the authentication method, notes on the required third-party account/costs, and a note that data will be sent to this service.

- OAuth: the primary button is "Authorize and sign in". It opens the system browser, and after returning to Mika it automatically verifies and reads the tools.
- API key: only shows the keys and other required fields that the preset declares, help on getting them, and "Connect and save"; supports multiple keys, as well as regular fields such as tenant, region and self-hosted address.
- No authentication: the primary button is "Connect".
- stdio: the command is not shown; only the required fields and the local environment status are shown. When a package needs to be downloaded, first show the package name, source and version, and only install and continue after the user confirms.

Connecting can be cancelled. Only a successful handshake, authentication and tool catalog read leads to the success page. The success page shows the real tool count and offers "Done" and "View tools".

On failure, keep the non-secret draft and the saved configuration, and clearly distinguish: authorization denied, invalid key, network failure, timeout, incompatible protocol, OAuth flow not supported, sandbox environment unavailable. Offer retry, re-authorize, change the key, or view technical details.

### 4. Custom server

The custom path keeps the three existing transports and full authentication capability, but is re-layered:

- Basic section: address or command, authentication details.
- Advanced section: transport, tool allowlist, local HTTP, trust annotations, timeout, result preview and cost budget.
- Custom services and preset services go into the same `McpServerStore`; on the task side there is no difference by origin.

### 5. Managing added services

Tapping a service opens a management page instead of popping up the full technical form directly:

- Status, last verification time, tool list.
- Retest, re-authorize/replace key, enable/disable.
- Advanced settings and custom parameters.
- Before deletion, explain that it only removes the configuration in Mika and does not revoke the third-party account authorization; if revocation is supported, provide a clear entry point but do not fake the result.

## General technical design

### 1. Versioned preset catalog

The catalog uses a versioned data file and contains no secrets. Each preset contains at least:

- A stable `id`, display name, description, category and a local icon/generic icon.
- The transport, and a URL or stdio command template.
- Authentication type: none, OAuth, fields.
- `fields` is an ordered dynamic form: each item has a stable field ID, user label, whether it is secret, whether it is required, validation and help; a secret item declares its delivery target such as Bearer, a named request header or an environment variable, and a regular item can declare a template position such as URL, header, argv or environment variable.
- Default security policy and whether it depends on the stdio environment; a stdio package needs to record its source, package name and a version pinned as far as possible.
- Optional custom request header templates and OAuth discovery configuration.

The tool catalog, descriptions and input schema do not go into presets; they still come from live tool discovery after connecting. Preset text is written in our own words.

User configuration stores the stable preset ID and the overrides the user actually made. Later preset updates by default only affect newly added items; the address, transport, authentication destination and command of existing items are not changed silently. Non-secret descriptions may update with the version.

### 2. Unified authentication and secret delivery

On top of the existing Bearer and OAuth, add general multi-field support and secret targets:

- A service can declare multiple secret fields and multiple regular required fields; the UI only shows the items that the preset actually declares.
- A secret can be delivered to `Authorization: Bearer …`, a secret request header with a specified name, or a stdio process environment variable.
- Regular fields can be filled into URL, request header, argv or environment variable templates declared by the preset; secrets must not go into the URL or argv.

Secret values are all stored by encrypted storage keyed by "service configuration ID + field ID". Regular `headers` still only store non-secret values; secret request headers must not land in that field. The stdio launcher gets an explicit, minimal set of environment variables and does not inherit the environment of the Mika process or of model providers.

OAuth keeps reusing the existing discovery, dynamic registration, PKCE, callback and refresh. When a third party does not support the required flow, report it clearly and offer the other authentication methods that the preset declares; no implicit downgrade to an insecure endpoint.

### 3. Configuration and connection transaction

Choosing a preset generates a regular `McpServerConfig`, which then goes through the same verification and connection path as a custom one:

```text
Not configured → Awaiting authorization/key → Connecting → Connected and enabled
                              └→ Connection failed (can edit/retry)
```

- Saving the configuration, saving secrets and a failed connection must not leave a fake success state.
- A failed configuration is disabled by default and kept, to make fixing it easy; the user can delete it.
- Tasks still only read services that are enabled and actually connectable; the existing 15-second total connection budget and failure isolation are unchanged.
- Task end, cancellation and failure still close the HTTP session or stdio process through the existing scope.

### 4. Compatibility, backup and updates

- An old `mcp-servers.json` without preset fields is read as custom configuration, and the original behavior is unchanged.
- New fields use default values and an explicit serialization policy; an old version reading the new configuration must not expose secrets in regular fields.
- The existing encrypted secret backup is extended to the new secret types; after a restore, a real connection must still verify them, and they are not declared usable directly.
- The catalog snapshot carries a format version; damaged or unknown entries are skipped and logged without affecting other entries.

### 5. Security boundaries

- Preset services and custom services go through the same URL, redirect, private-network HTTP and OAuth endpoint checks.
- Built in does not mean trusted: the default is still `Restricted`, and results and instructions are still marked untrusted.
- High-risk services do not automatically get payment, confirmation or other extra authorization because they are built in.
- Remote presets only allow official endpoints; verifiable stdio packages must record their source, and community-hosted proxies are not used as preset secret destinations.
- The catalog contains no custom executable install scripts; stdio only starts the declared argv, and secrets do not go into argv.
- When a stdio package needs to be downloaded, the user first confirms the package name, source and version, then it runs through the unified package install/cache path; a preset must not carry its own download command or download silently the first time.
- Catalog verification or real service acceptance must not use the user's private accounts, keys or task content.

## Implementation scope boundaries

Expected to touch:

- The app's preset catalog data, parsing and validation.
- Preset association in `McpServerStore` / the configuration model, general secret delivery and reuse of the guided OAuth flow.
- Explicit environment variable passing in the stdio launcher, sandbox adaptation, and the unified, user-confirmed package install and cache path.
- MCP home, catalog, details/connection, success and management pages.
- All existing language resources, backup and restore.
- JVM, UI, catalog integrity and real service contract tests.

Does not modify inbound `McpRpc`, `McpTaskTools` or the computer connection permission policy.

## Verification and acceptance

### Automated

- Catalog format, unique IDs, URL/command templates, authentication targets, icons and completeness across all languages.
- For each authentication target: secret storage, request/environment injection, backup and restore, and no leaks in logs; dynamic forms and template validation for multiple secrets and regular required fields.
- Migration of old configurations, per-item isolation of a damaged catalog, unknown versions, and preset updates not changing the secret destinations of existing items.
- State machine for OAuth, API key, no authentication, custom, and connection failure/cancel/retry.
- stdio argv does not go through a shell, environment allowlist, process and lease cleanup; confirmation is required before a package download, nothing runs on cancel, and cache reuse is consistent with the version prompt.
- Catalog and custom services end up producing the same `McpConnection`, and the existing Agent tool assembly shows no regression.
- `:core:test`, `:app:testDebugUnitTest` and related UI/androidTest; run according to the project's existing conventions.

### Real service acceptance

- Run bulk, secret-free endpoint and protocol checks on the catalog, distinguishing "verified" from "not yet verified", and do not treat presence in the catalog as proof that it can connect.
- Use dedicated test accounts to cover representative services for OAuth, API key, no authentication and stdio; do not write logic that only works for one vendor.
- Cover wrong keys, revoked authorization, token refresh, service offline, tool pagination and large results.
- On a real device, verify the full add flow, real calls during a task, cleanup at task end, and basic layout in all UI languages.

### User acceptance criteria

1. In the first version, the full preset catalog can be browsed and searched, without locking services into batches.
2. Preset users do not need to fill in a URL or choose a transport.
3. The main action for OAuth users is authorizing; API key users fill in only the key by default.
4. After success, the real tool count is shown; a failure has a clear reason and next step.
5. The custom entry point keeps its full capability.
6. Any single broken preset does not affect other services or tasks.
7. Secrets do not appear in the catalog, regular configuration, argv, URL or logs.

## Confirmed decisions

1. Adopt "full built-in catalog + custom setup": not just polishing the form, and no online market in the first version.
2. The first version does not limit the catalog size by first batch/second batch; the general mechanism is implemented once, and services are compiled and verified in bulk.
3. The user only needs to understand "if there is a preset, authorize/fill in the key; if there is no preset, use a custom server".
4. Presets do not create a separate MCP implementation; in the end they share the existing connection and task paths with custom services.
5. Confirm the local HTML prototype before implementing the app UI.
6. Remote presets only include the service's official endpoints; stdio may include official packages or reviewed packages whose source can be verified; community-hosted proxies only go through the user's custom path and are not used as preset secret destinations.
7. When a stdio package needs to be downloaded, show the package name, source and version, and only install and cache it through the unified path after the user explicitly confirms; no silent download.
8. The preset schema and dynamic form support multiple secrets and regular required fields such as tenant, region and self-hosted address; the user only sees the items that the service needs.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
