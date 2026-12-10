# Read-only web console: read-only endpoints on the phone (Mika Anywhere P0)

This is the first phase of "Mika Anywhere". This document only covers the **phone side**: the three read-only APIs used by the web console. The browser page and the gateway sessions live in the gateway (`companions/relay/console.go`); for deployment and session details see [`companions/relay/CONSOLE.md`](../../companions/relay/CONSOLE.md) (in English); for the design and phasing discussion see upstream issue #372.

Read-only: it does not dispatch, does not answer, does not cancel, and does not touch any setting on the phone.

## Scope

- **Three new read-only endpoints on the phone**: the conversation list, the turns of one conversation (paged), and the running tasks.
- **No change to the execution path**: no new tools, no looser approval, no touching payment or takeover; answering, dispatching and cancelling still go through the existing task API.
- **Gateway side**: the `/app` page, sign-in sessions and the `/web/api` read-only proxy are in `companions/relay/console.go`; the phone is only responsible for the endpoints below.

## Trust boundary

```text
Browser ──HTTPS/Cookie──> relay gateway ──WSS (paired device channel)──> phone
                                   │
                          the gateway keeps the phone token for each session in memory
```

- The phone still only accepts `Authorization: Bearer <phone access token>`, and **rejects requests that carry `Origin`** (against DNS rebinding). The gateway is responsible for stripping the `Origin` and Cookie sent by the browser, swapping in the token the gateway holds, and then forwarding.
- The gateway therefore changes from "forwarding transparently only" to "holding the phone token for the duration of the session"; the token is not persisted to disk and becomes invalid when the gateway restarts. The gateway can still see the forwarded content (same as the existing CLI / MCP; it is not end-to-end encrypted), so using your own, trusted gateway is a precondition.
- These three endpoints add no new trust decisions: they go through the same `RemoteAccess` as the existing `/api/v1`, and the failure cooldown and private-address restrictions are unchanged.

## HTTP contract

Authentication is the same as for the task API (`RemoteAccess`), and the failure cooldown and private-address restrictions are unchanged. The read-only endpoints are mounted under `/api/v1`:

### `GET /api/v1/conversations?limit=20`

`limit` 1–50, default 20. Most recent first; conversations without content are not listed.

```json
{
  "conversations": [
    { "conversation": "8f…", "title": "订一张高铁票", "updated_at_ms": 1762400000000,
      "pinned_at_ms": 1762400001000, "turn_count": 6 }
  ]
}
```

### `GET /api/v1/conversations/{id}?from=0&limit=10`

- `limit` 1–10, default 8; when `from` is not given, the last segment is returned (opening a conversation shows the latest few turns first).
- The returned `from` is the actual starting point and `total` is the total number of turns; to page back, use `from = current from − limit`.
- Over-long fields are truncated and marked with `truncated`: the user's own words 2,000 characters, the answer 4,000 characters, notes 500 characters, each steer message 500 characters, and at most 10 steer messages. Truncation is by code point, so it never cuts an emoji in half.
- A page holds at most 10 turns, and the items of a single turn total about 35 KB (estimated at 3 bytes per CJK character), keeping the whole page within the relay's 1 MiB single-frame limit.

```json
{
  "conversation": "8f…", "title": "订一张高铁票", "total": 6, "from": 4,
  "turns": [
    { "index": 4, "user_text": "帮我改签到下午", "outcome": "改好了…", "status": "succeeded",
      "run_id": "…", "steers": ["顺便选靠窗"], "truncated": false }
  ]
}
```

`status` matches what is in the conversation file: `succeeded` / `unverified` / `failed` / `cancelled`.

### `GET /api/v1/running`

Tasks that are running, queued or waiting for the user at this moment, **including those started on the phone**. `status` uses the task API's terms (`running`, `queued`, `paused`, `waiting_for_answer`, `waiting_on_phone`); `needs_you` means the user has to be present to handle something (answer, confirm, take over). Goal 1,000 characters, progress 500 characters, over-long values marked `truncated`; at most 20 entries.

```json
{
  "running": [
    { "conversation": "8f…", "goal": "整理昨天会议的待办", "status": "running", "run_id": "…",
      "step": 4, "progress": "正在读会议记录", "needs_you": false, "truncated": false }
  ]
}
```

The `capabilities` of `/api/v1` gains `conversations` and `running`.

## Gateway side

The browser page, sign-in sessions and the `/web/api` read-only proxy are in `companions/relay/console.go`; see [`CONSOLE.md`](../../companions/relay/CONSOLE.md) for details. Key points: the browser signs in once with the same phone access token, and the token is kept only in the gateway's memory; only these few read-only paths are let through, and only GET is allowed; the console is enabled only when `conversations` and `running` appear in the `capabilities` of the phone's `/api/v1`, otherwise it prompts the user to update the phone app.

## Security red lines (this phase and later)

- Payment confirmation and takeover still happen only on the phone; remote runs always start in Ask mode.
- Model keys, OAuth tokens, the lock screen PIN and ADB keys are never sent down to the browser.
- A web session cannot newly enable or widen phone capabilities (accessibility service, Wireless debugging, root, sandbox network access, the app access list).
- The console can only read; it cannot dispatch, answer, steer or cancel through these endpoints.

## Known limitations

- Read-only: it cannot send messages, dispatch, answer, steer or cancel, and cannot change settings.
- No screen images, files, file cards, run timeline, scheduled tasks, or memory/skill settings.
- Conversation content is read as is: screen markers, attachment lines and the like that the user sent at the time are still in the text; each turn is truncated (see the limits above), and the full content stays only on the phone.
- No streaming output; the caller sees an answer only after it has been written to the conversation.
- The list is sorted by the conversation file's modification time; there is no search, pinned-first sorting or filtering by task yet.

## Verification

```sh
# Kotlin read-only API and app-side reading
./gradlew :core:test --tests "com.wangzan101.mika.core.remote.CompanionApiTest" \
  :app:testDebugUnitTest --tests "com.wangzan101.mika.chat.RemoteConversationReaderTest"

# Compile
./gradlew :app:compileDebugKotlin
```

## Next steps

For P1, which lets the browser send messages/dispatch, steer, answer and cancel: besides a controlled POST allowlist and CSRF protection in the gateway, we first have to decide how the task API operates on ordinary conversations on the phone. The existing remote entry point only accepts conversations with the `mcp-` prefix and cannot write directly into conversations on the phone. Screen preview, chunked files and SSE come later.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
