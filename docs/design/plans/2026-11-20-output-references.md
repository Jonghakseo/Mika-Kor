# Output references Implementation Plan

> Implemented: 2026-11-20, commits 843f76869 and 7edc0747f.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Let files the model produces in `/workspace` (charts/reports/audio/screenshots) be referenced, rendered and opened in the chat just like "user attachments".

**Architecture:** Three small pieces: (1) extract `/workspace/...` references from the Markdown of the model's reply (pure logic, testable on the JVM); (2) resolve a reference into "kind + host file"; (3) the chat screen reuses the photo grid / file card rendering of `AttachmentMessage`, and opening goes through `FileViewerScreen`. In addition, one prompt line guides the model to use this.

**Tech Stack:** Kotlin + Jetpack Compose; commonmark (already a dependency) for Markdown parsing; `SandboxPort.hostPath` for path resolution; reuse of `ViewerKinds`/`AttachmentMessage`/`FileViewerScreen`.

**Spec:** `docs/design/specs/2026-11-20-output-references-design.md`

## Global Constraints

- A reference is the `/workspace/...` path itself; no URL scheme is introduced and no new one-line text convention is added.
- Conversation-scoped: reuse the existing `workspace: () -> String` (conversation ID), cleared when the conversation ends, with no persistence across conversations.
- The sandbox security boundary is not changed: the resolved path still has to pass `SandboxPaths.normalize` / `hostPath` (out of bounds or escaping through a link never counts as a reference).
- All new strings go through `R.string`, with 11 languages added (the i18n test checks this).

## Review Focus

| Input/case | Expected behavior |
|---|---|
| The reference is `![alt](/workspace/a.png)` (image) or `[名](/workspace/a.csv)` (link) | Both extract `/workspace/...` |
| The body text mentions a bare `/workspace/c` (not a Markdown image/link) | Not treated as a reference |
| The path contains `..`, or `hostPath` returns null (out of bounds/escape/missing) | That reference is not rendered, no crash |
| The file is a non-media file such as .csv/.pdf/.py | Draw a file card (not the photo grid), opening it previews it |
| The file no longer exists (after the conversation is cleared) | The card shows "expired" or is not rendered at all, no crash |

---

### Task 1: Extract `/workspace` references from Markdown (pure logic)

**Files:**
- Modify: `app/src/main/java/com/wangzan101/mika/ui/MarkdownModel.kt`
- Test: `app/src/test/java/com/wangzan101/mika/ui/MarkdownModelTest.kt` (append if it already exists)

**Interfaces:**
- Produces: `fun MarkdownModel.workspaceRefs(markdown: String): List<String>`: returns the paths starting with `/workspace` among the `destination` of all `Image`/`Link` nodes in the Markdown (in order of appearance, deduplicated, kept as is including the `/workspace` prefix).

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun workspaceRefsExtractsImageAndLink() {
    assertEquals(
        listOf("/workspace/a.png", "/workspace/b.csv"),
        MarkdownModel.workspaceRefs("看图 ![图](/workspace/a.png) 和 [报告](/workspace/b.csv)"),
    )
}
@Test fun workspaceRefsIgnoresBareTextAndHttp() {
    assertEquals(emptyList<String>(), MarkdownModel.workspaceRefs("文件在 /workspace/c 里，外链 https://x.com/a.png"))
}
@Test fun workspaceRefsDeduplicates() {
    assertEquals(listOf("/workspace/a.png"), MarkdownModel.workspaceRefs("![x](/workspace/a.png) ![y](/workspace/a.png)"))
}
```

- [ ] **Step 2: Run the test to confirm it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.wangzan101.mika.ui.MarkdownModelTest"`
Expected: compilation fails / `workspaceRefs` is not defined

- [ ] **Step 3: Implement `MarkdownModel.workspaceRefs(markdown: String): List<String>`**

Parse with the commonmark `Parser` already in use, walk the `Image` and `Link` nodes, take the `destination` values that start with `/workspace`, and deduplicate in order. The rest of the Markdown (code blocks, plain text) naturally produces no Image/Link nodes and needs no special handling.

- [ ] **Step 4: Run the test to confirm it passes**

Run: same as above
Expected: PASS

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/wangzan101/mika/ui/MarkdownModel.kt app/src/test/java/com/wangzan101/mika/ui/MarkdownModelTest.kt
git commit -m "feat(markdown): 抽出回复里的 /workspace 引用"
```

---

### Task 2: Resolve a reference into "kind + host file"

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/chat/ui/WorkspaceRef.kt` (or merge into the existing attachment file, see below)
- Test: `app/src/test/java/com/wangzan101/mika/chat/ui/WorkspaceRefTest.kt`

**Interfaces:**
- Consumes: `MarkdownModel.workspaceRefs(markdown)` (Task 1)
- Produces:
  ```kotlin
  data class WorkspaceRef(val path: String, val host: java.io.File, val kind: ViewerKind)
  fun resolveWorkspaceRefs(sandbox: SandboxPort, workspace: String, refs: List<String>): List<WorkspaceRef>
  ```
  `kind` uses `ViewerKinds` (Image / other), and audio can be merged in later; `host` comes from `sandbox.hostPath(workspace, ref, forWrite=false)`, and when it is null the reference is dropped.

- [ ] **Step 1: Write the failing test** (with a fake `SandboxPort` whose `hostPath` returns a `File` for existing paths and null for out-of-bounds/`..` paths)

```kotlin
@Test fun resolveWorkspaceRefsDropsInvalid() {
    // fake hostPath: /workspace/a.png -> file, /workspace/../x -> null
    val r = resolveWorkspaceRefs(fake, "conv1", listOf("/workspace/a.png", "/workspace/../x"))
    assertEquals(listOf("/workspace/a.png"), r.map { it.path })
}
```

- [ ] **Step 2: Run the test to confirm it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.wangzan101.mika.chat.ui.WorkspaceRefTest"`
Expected: FAIL (type/function not defined)

- [ ] **Step 3: Implement `resolveWorkspaceRefs`**

For each ref: first check that `SandboxPaths.normalize(ref)` still starts with `/workspace`, then call `hostPath`, dropping it if null; `kind = ViewerKinds.of(null, host.name)`.

- [ ] **Step 4: Run the test to confirm it passes** → **Step 5: Commit** (`feat: 解析 /workspace 引用为宿主文件与类型`)

---

### Task 3: Render output references on the chat screen

**Files:**
- Modify: the rendering entry point for assistant messages (the Message rendering in `ChatScreen.kt` or near `MarkdownText.kt`), and the rendering primitives in `AttachmentMessage.kt`
- Test: manual verification + the JVM tests of Task 1/2 as the safety net (no instrumentation for the Compose UI)

**Interfaces:**
- Consumes: `MarkdownModel.workspaceRefs` (Task 1), `resolveWorkspaceRefs` (Task 2)

- [ ] **Step 1: Wire the references into assistant message rendering**

If the model's reply has `/workspace` references, render them below its Markdown text using the photo grid (images) + file cards (non-images) of `AttachmentMessage`; opening goes through `FileViewerScreen` (reusing the existing open logic, including workspace addressing).

- [ ] **Step 2: Manual/UI verification**: have the model write `![图](/workspace/a.png)` and `[表](/workspace/b.csv)`, and confirm that in the chat they render as a photo thumbnail and a file card respectively, and that opening them previews them.

- [ ] **Step 3: Commit** (`feat: 聊天渲染 /workspace 产出引用`)

---

### Task 4: Prompt guidance

**Files:**
- Modify: the "files/workspace" paragraph of the system prompt (the corresponding file under `core/src/main/resources/prompts/`)

- [ ] **Step 1: Add one sentence of guidance**

Tell the model: for images/files written to `/workspace`, writing them in the reply as Markdown `![描述](/workspace/xxx.png)` or `[文件名](/workspace/xxx.csv)` makes them render in the chat; when showing them to the user, prefer this over `share_file`.

- [ ] **Step 2: Run the prompt-surface / DocsConsistency related tests**

Run: `./gradlew :core:test`
Expected: the related prompt snapshot tests, if any, are updated; the rest PASS

- [ ] **Step 3: Commit** (`feat(prompt): 引导模型引用 /workspace 产出`)

---

## Self-Review conclusions

- Covers the three pieces of the spec + the prompt, with nothing missed.
- Task 1 is pure logic, testable on the JVM, and is the anchor of the whole chain; Task 3 is Compose UI and relies mainly on manual verification, so the testable logic (extraction/resolution) is all pushed down into Task 1/2.
- The five Review Focus items land respectively in Task 1 (bare text/http not extracted by mistake, deduplication), Task 2 (out-of-bounds/missing dropped) and Task 3 (non-media draws a card, expired does not crash).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
