# MCP service brand logos

Date: 2026-11-22

## Intent

The MCP service catalog / list / management pages currently use generic category icons (10 major categories) and a uniform Link icon, so you cannot tell which specific service it is. Change this to each service's real brand outline + official brand color, so it can be recognized at a glance.

## Goals / non-goals

- Goal: branded remote services show the brand outline + official brand color; unbranded stdio packages and custom servers fall back to the existing icons.
- Non-goals: do not chase official press kits; do not fetch images over the network at runtime; do not touch connection logic or secrets; do not add user-visible text (no translation burden across 12 languages).

## Constraints

- CLAUDE.md: brand marks belong to their respective brands, and attribution goes into `licenses/THIRD_PARTY_NOTICES.md`; the source of the icon set is not written into code / docs / commit messages (only into the notices).
- Data stays on this phone: logos are bundled into assets and not fetched at runtime (works offline, does not leak browsing history).
- The existing UI icon slot is an `ImageVector`; the project has no image loading library, and none is introduced.

## Approach (chosen: A + official brand colors)

- Source: a CC0 brand icon set, with the version pinned. `tools/mcp/build_logos.py` fetches it once and generates `app/src/main/assets/mcp/mcp-logos.json` (`id → {d, color}`), kept separate from `catalog.json` (the catalog only handles connections; logos are the presentation layer).
- Rendering: `McpLogos` uses Compose `PathParser` to turn a path into an `ImageVector` and caches it; the icon slot of a list row is still an `ImageVector`, so the change is confined to the call sites.
- Colors / dark mode: official brand colors are used as is. Dark brands (GitHub black, Slack purple, Notion black, etc.) would be invisible in dark mode, so the logo is placed on a **fixed light tile** (light in both modes) with the brand color as the foreground, which is the common approach on apps' "connected accounts" pages.
- Catch-all rules: custom server (no `presetId`) → Link; unbranded stdio package → category icon.

## Left to the implementer

- The curated mapping table of 212 `presetId → brand slug` entries (most map directly, a few need manual mapping, and about 22 stdio entries have no slug).
- Build details of PathParser → ImageVector, caching, and the token for the light tile.
- Tests: parsing of `mcp-logos.json`, slug coverage, the fallback path.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
