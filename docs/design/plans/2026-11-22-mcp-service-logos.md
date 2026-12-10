# MCP service brand logos Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the generic category icons on the MCP catalog/list/management pages with real brand outlines + official brand colors.

**Architecture:** A Python generator script fetches each preset's `path d` + brand color from a CC0 brand icon set pinned to a fixed version, and produces `assets/mcp/mcp-logos.json` (`presetId → {d, color}`, separate from catalog.json). In the App layer, `McpLogos` parses that JSON and uses Compose `PathParser` to lazily build the path into an `ImageVector` (cached); the three pages call `logo(id)` and, on a hit, use the brand logo (light tile + self-colored), otherwise fall back to the existing icon.

**Tech Stack:** Python 3 (generator script), kotlinx.serialization (parsing), Compose `PathParser`/`ImageVector` (rendering).

**Spec:** `docs/design/specs/2026-11-22-mcp-service-logos-design.md`

## Global Constraints

- Brand marks belong to their respective brands; the icon set's source and license attribution are written only into `licenses/THIRD_PARTY_NOTICES.md`, never into code/comments/commit messages.
- Logos are bundled into assets and never fetched from the network at runtime (works offline, does not leak browsing history).
- No image-loading library is introduced; the icon slot stays an `ImageVector`.
- No new user-visible copy (no burden of translating into 12 languages); do not touch connection logic, secrets, or the `McpPreset` model fields.
- Official brand colors are used as is; logos sit on a fixed light tile (light in both modes), so dark brands stay readable in dark mode.
- Catch-all: when `logo(id)` is null (stdio packages without a slug, custom servers), fall back to the existing category icon / `MikaIcons.Link`.

## Review Focus

1. **Near-white brand colors washing out on the light tile** → the generator clamps hex values whose luminance is too high down to a floor, guaranteeing contrast (pinned by a test).
2. **presetId with no matching slug** → `logo(id)` returns null, the page falls back to the category icon and does not crash (test pins `logo(unknown) == null`).
3. **mcp-logos.json corrupted / missing fields / invalid hex** → lenient parsing skips bad entries and returns the usable subset without crashing (pinned by a test).
4. **Custom servers (presetId = null) or saved servers whose presetId has no logo** → the list/management pages fall back to `MikaIcons.Link` (test pins the selection logic).
5. **Readability in dark mode** → the tile is always light and the icon is self-colored (a design decision, no runtime branch needed).

---

### Task 1: Logo generator script and `mcp-logos.json`

**Files:**
- Create: `tools/mcp/build_logos.py`
- Create: `tools/mcp/tests/test_build_logos.py`
- Create (generated, committed): `app/src/main/assets/mcp/mcp-logos.json`

**Interfaces:**
- Consumes: `app/src/main/assets/mcp/catalog.json` (reads `presets[].id` and `presets[].name`).
- Produces: `mcp-logos.json`, shaped `{"formatVersion":1,"logos":{"<presetId>":{"d":"<svg path d>","color":"<6-digit hex>"}}}`.

- [ ] **Step 1: Write the failing test** — `tools/mcp/tests/test_build_logos.py` (`python3 -I -m unittest discover -s tools/mcp/tests -p 'test_build_logos.py'`)

Assert with fixed fixtures:
- `slug_for("openai") == "openai"`, `slug_for("google-gemini") == "googlegemini"` (default: strip hyphens, lowercase), `slug_for("brave-search") == "brave"` (overridden by the override table).
- `parse_svg('<svg><path d="M0 0"/></svg>') == "M0 0"`; with multiple `<path>` elements, take the first `d`.
- `clamp_color("FFFFFF")` returns a darker value (luminance clamped to the floor), `clamp_color("181717")` is returned unchanged.
- End to end: given a fake catalog containing only `github`/`filesystem`, `generate(...)` produces `{"github": {...}}` and does not contain `filesystem` (skipped for having no slug).

- [ ] **Step 2: Run to confirm it fails**

Run: `python3 -I -m unittest discover -s tools/mcp/tests -p 'test_build_logos.py' -v`
Expected: FAIL (`build_logos` undefined / ImportError).

- [ ] **Step 3: Implement `tools/mcp/build_logos.py`**

Contents (following the style of `build_catalog.py`):
- An `ICON_SET_VERSION` constant (pin a recent version; during implementation confirm it exists via `unpkg.com/simple-icons@<ver>/` and write it into the script).
- `SLUG_OVERRIDES: dict[str, str]` (`presetId → icon set slug`) curated table; default rule `presetId.replace("-", "").lowercase()`.
- Download `_data/simple-icons.json` (pinned version) to build `slug → hex` (the slug is derived from the title by "strip non-alphanumerics, lowercase", including the `old` names of aliases); resolve the slug for each preset, and on a hit download `icons/<slug>.svg` and take its `d`.
- `clamp_color(hex)`: if the luminance (for example `0.2126 R + 0.7152 G + 0.0722 B`) exceeds the threshold, darken proportionally.
- `generate()` writes `app/src/main/assets/mcp/mcp-logos.json`; `--check` compares against the committed file and exits 1 on a mismatch.

- [ ] **Step 4: Run to confirm it passes + generate the output**

Run: `python3 -I -m unittest discover -s tools/mcp/tests -p 'test_build_logos.py' -v` → PASS; then `python3 -I tools/mcp/build_logos.py` to generate `mcp-logos.json`; `python3 -I tools/mcp/build_logos.py --check` → `ok`. Spot-check that `github` in `mcp-logos.json` has `color` `181717` and a `d` starting with `M`.

- [ ] **Step 5: Commit**

```bash
git add tools/mcp/build_logos.py tools/mcp/tests/test_build_logos.py app/src/main/assets/mcp/mcp-logos.json
git commit -m "feat(mcp): 生成服务品牌 logo 资产(mcp-logos.json)"
```

---

### Task 2: `McpLogos` model + parsing + ImageVector building

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpLogos.kt`
- Test: `app/src/test/java/com/wangzan101/mika/mcp/ui/McpLogosTest.kt`

**Interfaces:**
- Consumes: the asset `mcp/mcp-logos.json` (shape from Task 1).
- Produces:
  - `data class McpLogoData(val d: String, val color: String)`
  - `class McpLogos(val formatVersion: Int, val logos: Map<String, McpLogoData>)`, with companion `parse(text: String): McpLogos` (lenient, skips bad entries) and `load(context: Context): McpLogos`.
  - `fun McpLogos.logo(id: String): ImageVector?` (`PathParser` builds a 24×24 `ImageVector`, `fill = SolidColor(<parsed color>)`, cached internally in a `mutableMapOf`; an unknown id / invalid color returns null).

- [ ] **Step 1: Write the failing test** — `McpLogosTest.kt`

- Parse round trip: `McpLogos.parse("""{"formatVersion":1,"logos":{"github":{"d":"M0 0","color":"181717"}}}""").logos["github"] == McpLogoData("M0 0","181717")`.
- Lenient parsing: for input containing one `{"d":"","color":"181717"}` entry and one `{"d":"M0 0","color":"zzz"}` entry, these two are skipped after parsing and the rest are kept.
- `logo("github")` is non-null with `width == 24.dp && height == 24.dp && viewportWidth == 24f`; `logo("filesystem") == null` (unknown id).
- Color parsing: `color("181717") == Color(0xFF181717)`, `color("zzzzzz")` throws or is treated as null (making `logo` return null).

- [ ] **Step 2: Run to confirm it fails**

Run: `./gradlew :app:testDebugUnitTest --tests com.wangzan101.mika.mcp.ui.McpLogosTest`
Expected: FAIL (`McpLogos` / `McpLogoData` undefined).

- [ ] **Step 3: Implement `McpLogos.kt`**

`logo(id)` uses `ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply { addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(color)) }.build()`; `color(hex)` parses `#RRGGBB`/`RRGGBB` by hand → `Color(0xFF000000L or hex.toLong(16))`, and throws `IllegalArgumentException` for anything that is not 6-digit hex. `load(context)` reads `context.assets.open("mcp/mcp-logos.json")`, and on an exception (file missing/corrupted) returns an empty `McpLogos`.

- [ ] **Step 4: Run to confirm it passes**

Run: `./gradlew :app:testDebugUnitTest --tests com.wangzan101.mika.mcp.ui.McpLogosTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/mcp/ui/McpLogos.kt app/src/test/java/com/wangzan101/mika/mcp/ui/McpLogosTest.kt
git commit -m "feat(mcp): McpLogos 解析并懒加载品牌 logo 为 ImageVector"
```

---

### Task 3: Brand self-coloring support in `IconTile` / `ListRow`

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/ui/components/Rows.kt` (`IconTile`, `ListRow`)

**Interfaces:**
- Produces:
  - `IconTile(icon: ImageVector, tone: TileTone = TileTone.Neutral, brand: Boolean = false)`: when `brand=true`, `bg = BrandTileBg` (fixed light `Color(0xFFF4F4F5)`) and `fg = Color.Unspecified` (renders the vector's own colors); otherwise keeps `tone.colors(...)`.
  - `ListRow(icon: ImageVector?, ..., brand: Boolean = false, ...)`: passes `brand` through to `IconTile`.

- [ ] **Step 1: Modify `IconTile`** to add the `brand` parameter and the `BrandTileBg` constant (semantics as above).

- [ ] **Step 2: Modify `ListRow`** to add a `brand: Boolean = false` parameter and pass it through (`if (icon != null) IconTile(icon, tone, brand)`).

- [ ] **Step 3: Verify compilation**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL (this task has no standalone JVM test; the behavior is verified on the pages in Task 4/5 and on a real device).

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/ui/components/Rows.kt
git commit -m "feat(ui): IconTile/ListRow 支持品牌自着色浅色 tile"
```

---

### Task 4: Wire logos into the three pages

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpCatalogScreen.kt` (the preset row around line 170)
- Modify: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpServersScreen.kt` (the server row at line 111)
- Modify: `app/src/main/java/com/wangzan101/mika/mcp/ui/McpServerManageScreen.kt` (the status row at line 94)

**Interfaces:**
- Consumes: `McpLogos.load(context)`, `McpLogos.logo(id)`, `ListRow(..., brand = ...)`.
- Rule (the same in all three places): `val logo = presetIdOrNull?.let { logos.logo(it) }`; `ListRow(icon = logo ?: fallbackIcon, brand = logo != null, ...)`.
  - Catalog: `fallbackIcon = McpCategory.icon(McpCategory.of(p))`, key is `p.id`.
  - List: `presetIdOrNull = server.presetId`, `fallbackIcon = MikaIcons.Link`.
  - Management page: `presetIdOrNull = config.presetId`, `fallbackIcon = MikaIcons.Link`.
- Each screen has `val logos = remember(context) { McpLogos.load(context) }` (`context = LocalContext.current`).

- [ ] **Step 1: Wire up the catalog page** (`McpCatalogScreen`).

- [ ] **Step 2: Wire up the list page** (`McpServerList`).

- [ ] **Step 3: Wire up the management page** (`McpServerManageScreen`).

- [ ] **Step 4: Compile + existing tests**

Run: `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --tests com.wangzan101.mika.settings.McpCatalogAssetsTest`
Expected: BUILD SUCCESSFUL (no regression in the existing catalog test).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/mcp/ui/McpCatalogScreen.kt app/src/main/java/com/wangzan101/mika/mcp/ui/McpServersScreen.kt app/src/main/java/com/wangzan101/mika/mcp/ui/McpServerManageScreen.kt
git commit -m "feat(mcp): 目录/列表/管理页显示服务品牌 logo"
```

---

### Task 5: Attribution notices + real-device verification

**Files:**
- Modify: `licenses/THIRD_PARTY_NOTICES.md`

- [ ] **Step 1: Append an attribution entry** (Source / License: CC0 / Usage: the brand outline glyphs in `mcp-logos.json`; state that brand trademarks belong to their respective brands).

- [ ] **Step 2: Build the APK**

Run: `./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Real-device verification**

Install on a test phone, go to Settings > MCP servers > Browse service catalog, and confirm: (1) GitHub/Slack/Notion and the like show the brand outline + brand color (light tile); (2) a stdio preset (such as Filesystem) has no logo and falls back to the Terminal/category icon; (3) after switching to dark mode, dark brands (GitHub) are still readable on the light tile; (4) in the server list, a connected GitHub (if any) shows the brand logo and custom servers show Link.

- [ ] **Step 4: Commit**

```bash
git add licenses/THIRD_PARTY_NOTICES.md
git commit -m "docs: 品牌 logo 第三方署名"
```

---

## Self-Review

- **Spec coverage**: brand outline + brand color (Task 1/2), self-colored light tile (Task 3), wiring into three pages (Task 4), attribution (Task 5), catch-all rule (the three places in Task 4 + the `logo==null` test in Task 2), no network/no image library/no model field changes (Global Constraints).
- **Type consistency**: `McpLogoData(d, color)` and `McpLogos.parse/load/logo(id): ImageVector?` are defined in Task 2 and consumed in Task 4 as `logo(it)`; naming is consistent.
- **Review Focus**: each of the 5 items is pinned to Task 1 (clamp_color), Task 2 (unknown/corrupted/invalid hex), Task 4 (null presetId falls back to Link), and the Task 3 design (light tile).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
