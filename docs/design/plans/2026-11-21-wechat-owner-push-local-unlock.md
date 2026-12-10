# Proactive push of results to WeChat + opt-in unlock for local tasks Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give Ui tasks a tool with which "the model can send the result to the owner's WeChat when the intent is explicit"; add a "Run tasks while locked" switch to settings, off by default, and complete the localEnabled unlock authorization chain.

**Architecture:** F1 follows the capability plugin pattern: a new WechatOwnerCapability in core (port interface + intent gate + tool definition), implemented on the app side by AndroidWechatOwnerPort (snapshot/re-check/Outbox idempotency), and injected by TaskRun gated on source + intent. F2 reuses the TaskRelock/guard system merged today and only adds the localEnabled configuration chain (DeviceAccess→DeviceAccessSettings→TaskUnlockPolicy→settings UI).

**Tech Stack:** Kotlin, coroutines, Jetpack Compose, the existing Outbox/WechatStore/TaskRelock foundations.

**Spec:** `docs/design/specs/2026-11-21-wechat-owner-push-local-unlock-design.md`
**Research notes (interface and guardrail details):** research notes within the session (not checked in); the interfaces and guardrails needed have all been copied into the Spec above, and the Spec is authoritative

## Global Constraints

- General AOSP, no brand special cases; no external project name appears in code/comments/docs.
- Every new user-visible string must be present in all 11 language directories: values, values-zh, values-b+zh+Hant, values-ar/es/fa/in/ja/ko/pt/ru/tr.
- Tool descriptions go into `core/src/main/resources/prompts/tools/`; the golden file regeneration command must contain both filters: `./gradlew :core:test --tests '*PromptSurface*' --tests '*PromptLayoutTest*' -PupdateSnapshots` (sizes.txt belongs to PromptLayoutTest).
- Regression command: `./gradlew :core:test :app:testDebugUnitTest` (bare `:app:test` is forbidden, it runs out of memory).
- Reuse the existing TaskRelock/guard/recovery chain; do not bring over another relock implementation.
- A new ToolLabels label must pass ToolLabelsTest full coverage; a new Risk.Write tool goes into the ToolRiskTest allowlist.

## Review Focus

1. An explicit English intent ("send the result to my WeChat") must hit the gate, and negative sentences ("不要发我微信" (don't send it to my WeChat) / "don't send to my wechat") must not; the fork version only has Chinese patterns, and this plan fixes that (Task 1 tests).
2. Sending the same text a second time within the same run must not deliver it again, and returns the old status (Task 2 sender tests).
3. If the WeChat channel is rebound/disabled in the middle of a run, sending must return unavailable and send nothing at all (Task 2 sender tests).
4. If the user turns off the local switch during wake-up, the flow must abort before the credential is entered (Task 3 DeviceAccess tests).
5. Turning on the local switch must not turn on the remote switch, and vice versa (Task 3 settings persistence tests).

---

### Task 1: F1 core: WechatOwnerCapability and the intent gate

**Files:**
- Create: `core/src/main/kotlin/com/wangzan101/mika/core/cap/wechat/WechatOwnerCapability.kt`
- Create: `core/src/main/resources/prompts/tools/wechat_send_owner.md`
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/tool/AgentTool.kt` (Verb enum)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/cap/wechat/WechatOwnerRequestTest.kt`
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/cap/wechat/WechatOwnerToolTest.kt`

**Interfaces:**
- Produces (later tasks depend on these; the signatures are fixed):
  - `interface WechatOwnerPort { suspend fun send(text: String): WechatOwnerResult }`
  - `data class WechatOwnerResult(val status: Status, val message: String? = null) { enum class Status { Delivered, Uncertain, Failed, Unavailable } }`
  - `fun explicitWechatOwnerRequest(goal: String): Boolean`
  - `class WechatOwnerCapability(private val port: WechatOwnerPort?) : CapabilityProvider` (id is `"wechat_owner"`; when port is null it provides no tools, and sections are empty too)
  - Tool name `wechat_send_owner`, parameter `text` (1–4000 characters), Risk.Write, offScreen, logged
  - `Verb.WechatSendOwner` (one more value in the AgentTool.kt enum, placed by alphabetical neighbors)

- [ ] **Step 1: Write the failing test WechatOwnerRequestTest**

Assertions (Chinese and English patterns + negation exclusion + long sentences not cut off):
- `explicitWechatOwnerRequest("把今天的新闻摘要发到我的微信")` == true
- `explicitWechatOwnerRequest("查一下快递进度,结果发我微信")` == true
- `explicitWechatOwnerRequest("summarize my emails and send the result to my WeChat")` == true
- `explicitWechatOwnerRequest("把结果发到我的微信,顺便订个闹钟明早八点提醒我带上伞出门")` == true (a long sentence beyond the 18-character window still hits)
- `explicitWechatOwnerRequest("不要把结果推送到我的微信")` == false
- `explicitWechatOwnerRequest("don't send anything to my wechat")` == false
- `explicitWechatOwnerRequest("帮我看看微信里有什么新消息")` == false (reading WeChat ≠ sending to WeChat)
- `explicitWechatOwnerRequest("今天天气怎么样")` == false

- [ ] **Step 2: Run `./gradlew :core:test --tests '*WechatOwnerRequest*' -q` and confirm that everything fails to compile (the class does not exist)**

- [ ] **Step 3: Implement WechatOwnerCapability.kt**

Three parts, with all comment wording written ourselves:
1. `WechatOwnerPort` / `WechatOwnerResult` (signatures in Interfaces).
2. `explicitWechatOwnerRequest(goal)`: a Chinese pattern (send verb group × "我的微信/我微信" (my WeChat)) + an English pattern (send/deliver × my wechat), each with exclusion by a negation prefix ("不"/"别"/"无需"/don't/do not/never); **no character-distance window** (fixes the fork's defect of missing long sentences). Implemented with two groups of Regex; the pattern tables are file-level private vals, so more languages can be added later.
3. `WechatOwnerCapability`: when port is non-null and the tool is offered, sections give a self-written code of conduct (use it once, only when the user explicitly asks; send only the final result and its uncertainties; accepted by the API ≠ read; report failure/uncertainty truthfully and never resend automatically; never use the WeChat app or a browser as a stand-in). execute calls port.send, maps status to ok true/false, and passes message through.

- [ ] **Step 4: Write the tool description `prompts/tools/wechat_send_owner.md`**

2–3 lines of English (in the same style as the existing tool descriptions): send the final result to the owner's bound WeChat private chat; use it once, only when the user explicitly asks; do not send the same text twice; delivered does not mean read, and say so truthfully when it fails.

- [ ] **Step 5: Add `WechatSendOwner` to Verb in AgentTool.kt; write WechatOwnerToolTest and run it green**

WechatOwnerToolTest: when port is null, tools() is empty; when port is given a fake implementation, tools() contains wechat_send_owner with Risk.Write; text over 4000 characters is rejected; when port returns Unavailable, the result is isError and the message is truthful.
Run: `./gradlew :core:test --tests '*WechatOwner*' -q`, all green.

- [ ] **Step 6: Commit**

`feat(wechat): 机主结果推送能力与显式意图闸门(core)`

### Task 2: F1 app: sender, binding lookup, TOCTOU re-check, assembly

**Files:**
- Create: `app/src/main/java/com/wangzan101/mika/wechat/WechatOwnerSender.kt`
- Modify: `app/src/main/java/com/wangzan101/mika/wechat/WechatStore.kt` (add boundOwnerPeer at the end)
- Modify: `app/src/main/java/com/wangzan101/mika/wechat/WechatChannel.kt` (add an accepts re-check before sending on the text path)
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/assembly/TaskTools.kt` (add a wechatOwner parameter to toolDispatcher + register the provider)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskRun.kt` (gated injection where tools are assembled)
- Modify: `app/src/main/java/com/wangzan101/mika/chat/ui/ChatViewModel.kt` (ToolLabels +1 line)
- Modify: `app/src/main/res/values*/strings_tools.xml` (11 directories, +1 entry each)
- Test: `app/src/test/java/com/wangzan101/mika/wechat/WechatOwnerSenderTest.kt`
- Modify: `app/src/test/java/com/wangzan101/mika/wechat/WechatStoreTest.kt` (+1), the ToolRiskTest allowlist

**Interfaces:**
- Consumes: Task 1's `WechatOwnerPort`/`WechatOwnerResult`/`explicitWechatOwnerRequest`/`WechatOwnerCapability`.
- Produces: `fun WechatStore.boundOwnerPeer(): WechatPeer?` (four conditions: enabled + has an account + the owner's contextToken is non-empty + a thread already exists; returns null when they are not met).

- [ ] **Step 1: Write the failing test WechatOwnerSenderTest**

Use a fake store/fake channel (the same kind of fake as the project's existing tests; see how WechatStoreTest is written):
- Normal path: the owner binding exists at snapshot time and still exists at send time → status Delivered, and the Outbox delivery id has the `owner-send:<runKey>:` prefix.
- Rebinding invalidates: after the snapshot, change the bound account → send returns Unavailable, and channel is never called (assert 0 calls with a counting fake).
- Idempotency: calling send twice with the same runKey and the same text → the second call returns the status of the first, and channel is called only once.
- Uncertain is not resent: the first delivery result is Uncertain, calling again with the same text → still Uncertain, channel still called once.

- [ ] **Step 2: Run `./gradlew :app:testDebugUnitTest --tests '*WechatOwnerSender*' -q` and confirm it fails to compile**

- [ ] **Step 3: Implement**

- `WechatStore.boundOwnerPeer()` (~10 lines, semantics in Interfaces).
- `WechatOwnerSender.kt`: `class AndroidWechatOwnerPort(app: MikaApp, private val runKey: String) : WechatOwnerPort`: snapshots expectedAccount+expectedPeer at construction; at send time re-reads the store and compares (mismatch → Unavailable, nothing sent); delivery id `owner-send:<runKey>:<sha256(threadId+text).take(16)>`; idempotent through outbox.deliver; Delivered/Uncertain/Failed mapped from the delivery result.
- `WechatChannel.kt`: on the text send path, inside the IO block before the API is actually called, add `if (!store.accepts(peer, account)) return <failure>` (the image path already has the same check; copy the shape of its judgment; the isAlive check at the entry stays untouched).

- [ ] **Step 4: Assembly and gating**

- `TaskTools.toolDispatcher(...)`: add the parameter `wechatOwner: WechatOwnerPort? = null`; add `WechatOwnerCapability(wechatOwner)` to the providers list the same way the existing object : CapabilityProvider entries are attached; append to allTools (see how the neighboring capabilities do it).
- Where tools are assembled in `TaskRun.kt`: `wechatOwner = if (provenance.origin == RunOrigin.Ui && !conditionCheck && explicitWechatOwnerRequest(task)) AndroidWechatOwnerPort(app, runKey) else null` (runKey uses the unique key the run already has; if there is none, use conversationId + the start time).
- `ChatViewModel.kt` ToolLabels: `"wechat_send_owner" to R.string.tool_wechat_owner`.
- Add `tool_wechat_owner` to strings_tools.xml in each of the 11 values directories (the English default carries the meaning "send to my WeChat", and each language is translated in the style of the existing strings in the same file).

- [ ] **Step 5: Run the tests + regenerate the golden files**

```
./gradlew :app:testDebugUnitTest --tests '*Wechat*' -q
./gradlew :core:test --tests '*PromptSurface*' --tests '*PromptLayoutTest*' -PupdateSnapshots -q
./gradlew :core:test -q
```
All green (if ToolRiskTest blocks the new tool, register it through the allowlist mechanism).

- [ ] **Step 6: Commit**

`feat(wechat): 机主结果推送发送器与门控装配(app)`

### Task 3: F2: the localEnabled unlock authorization chain and the settings switch

**Files:**
- Modify: `core/src/main/kotlin/com/wangzan101/mika/core/device/DeviceAccess.kt` (add localEnabled/beginLocalAttempt to the store interface; split a local branch out of unlock)
- Modify: `app/src/main/java/com/wangzan101/mika/settings/DeviceAccessSettings.kt` (add a field to config, setLocalEnabled, beginLocalAttempt, persistence)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskUnlockPolicy.kt` (add a localUnlockEnabled parameter + a Ui branch)
- Modify: `app/src/main/java/com/wangzan101/mika/task/TaskRun.kt` (the unlock block chooses unlockLocal by source; three branches of failure text)
- Modify: `app/src/main/java/com/wangzan101/mika/device/ui/DeviceAccessSection.kt` (add a localTasks variant)
- Modify: the settings "Task running" page (`SettingsSubPages.DuringWorkScreen` and `SettingsScreen`, to host the local switch)
- Modify: `app/src/main/res/values*/strings_device_access.xml` (11 directories, +5 keys each: device_local_group/title/sub/foot/unlock_failed)
- Test: `core/src/test/kotlin/com/wangzan101/mika/core/device/DeviceAccessTest.kt`(+3)
- Test: `app/src/test/java/com/wangzan101/mika/settings/DeviceAccessSettingsTest.kt`(+1)
- Test: `app/src/test/java/com/wangzan101/mika/task/TaskUnlockPolicyTest.kt`(+2)

**Interfaces:**
- Produces: `DeviceAccessStore.localEnabled: Boolean`, `DeviceAccessStore.beginLocalAttempt(): Boolean` (the interface default implementations both return false); `TaskUnlockPolicy(localUnlockEnabled: () -> Boolean = { false }, …the rest unchanged)`.

- [ ] **Step 1: Write the failing tests (core DeviceAccessTest +3)**

- Independent local authorization: with remote enabled=false and localEnabled=true, allowed() is true on the local branch and false on the remote branch.
- Permission revoked during wake-up: allowed() is re-read before every operation; when it is true the first time and false the second, the flow aborts before the credential is entered (the fake credential injection count is 0).
- Screen off but not locked also counts: when the screen is off but there was no secure lock to begin with, performedUnlock is true (our `woke || !wasSecure` semantics; add a test case to pin it).

- [ ] **Step 2: Write the failing tests (two places in app)**

DeviceAccessSettingsTest +1: localEnabled is persisted independently (writing true does not affect enabled; the blocked placeholders of beginAttempt and beginLocalAttempt do not affect each other).
TaskUnlockPolicyTest +2: authorization for the Ui source is granted and withdrawn in real time with localUnlockEnabled (the lambda is re-checked on every call); the Mcp source is never authorized under any combination of switches.

- [ ] **Step 3: Run the three test classes and confirm compilation/assertion failures**

`./gradlew :core:test --tests '*DeviceAccess*' -q; ./gradlew :app:testDebugUnitTest --tests '*DeviceAccessSettings*' --tests '*TaskUnlockPolicy*' -q`

- [ ] **Step 4: Implement the core + app authorization chain**

- `DeviceAccess.kt`: add two members to the store interface (default false); merge `unlock(authorized)`/`unlockLocal(authorized)` into a private `unlockUsing(local, …)`, with `allowed()`/`prepare()` branching on local, and going through the corresponding begin*Attempt before entering the credential; no "local early return" branch (our performedUnlock semantics already cover it).
- `DeviceAccessSettings.kt`: add `localEnabled` to config (default false, persistence backward compatible with the field missing); `setLocalEnabled` (when the write fails, switch it back off, delete the file, then throw); `beginLocalAttempt` (a separate blocked key).
- `TaskUnlockPolicy.kt`: add `localUnlockEnabled: () -> Boolean = { false }`; `origin == Ui && localUnlockEnabled()` → authorized (the judgment lambda is re-checked on every call, not cached).
- The unlock block of `TaskRun.kt`: `origin ∈ {Ui, Trigger} && settings.localEnabled` goes through unlockLocal; add a `device_local_unlock_failed` branch to the failure text (guard/relock/recovery logic is not touched at all).

- [ ] **Step 5: Settings UI + strings**

- `DeviceAccessSection.kt`: add a variant with the parameter `localTasks: Boolean = false` (group name/switch row/footnote use the text of the 5 new keys; the credential editing area is reused in full).
- Host the local switch on the "Task running" page (pass in DeviceAccessSettings; the footnote makes clear that it and the remote switch under "Connect a computer" do not affect each other).
- strings_device_access.xml in the 11 languages, +5 keys each.

- [ ] **Step 6: Run all related tests green**

`./gradlew :core:test --tests '*DeviceAccess*' -q; ./gradlew :app:testDebugUnitTest --tests '*DeviceAccess*' --tests '*TaskUnlockPolicy*' -q`

- [ ] **Step 7: Commit**

`feat(device): 本机任务亮屏解锁 opt-in 开关与授权链`

### Task 4: Full regression

- [ ] **Step 1:** `./gradlew :core:test :app:testDebugUnitTest --console=plain -q` all green (exit 0)
- [ ] **Step 2:** If TerminalHubTest fails on its own with the 15s timeout and the diff does not touch app/terminal: treat it as the known environment flakiness (memory terminalhub-test-local-flake), and rerun that class to confirm

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
