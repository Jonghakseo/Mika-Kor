# Model groups

A model group is an optional layer of configuration on top of "role → one or more concrete models". One member of a group is picked by the strategy to answer; when a call fails, the next member in the group can take over, without failing the whole task.

Single-model configuration stays as it is. Groups are only used when you want to give the main model, the vision model or the light model backup models.

## Configuration

- Settings > Model > Model groups: create, edit, delete.
- Each group has a name, a strategy and a member list; members can be enabled or disabled and moved up or down.
- A group can be chosen by any of the three roles, and is shown alongside concrete models on the role selection screen.
- A main model group requires all enabled members to support tool calling; a vision group requires at least one member that can see images. A light group has no requirement; members that do not support tools are skipped when tools are needed.

Storage is still `files/settings/providers.json`:

```json
{
  "groups": [
    {
      "id": "g-...",
      "name": "主力兜底",
      "strategy": "failover",
      "sticky": true,
      "members": [
        {"config": "c-...", "priority": 0, "weight": 1},
        {"config": "c-...", "priority": 1, "weight": 1}
      ]
    }
  ],
  "uses": {
    "Main": {"use": "group", "group": "g-..."}
  }
}
```

Group members reference config ids in `providers`. A config therefore gains another lifecycle, "referenced by a group", and `ProviderStore.prune` counts group members as "in use".

## Strategies

- `failover` (default): in ascending `priority` order; the next one is only used when the previous one fails.
- `weighted`: a new conversation picks a member by weight and then sticks to it; it is not round-robin per request.
- `least-latency`: sorted by recent success rate and latency; members with few samples keep some exploration.
- `cost-first`: by the members' cost level; there is no UI for filling in cost levels yet, so it falls back to priority for now.

`sticky` is on by default: the same conversation stays on one member, which protects the prefix cache. It only switches on failure.

## Failover

| Error | Retry the same member | Switch member |
| --- | --- | --- |
| Rate limit, 5xx, network, stream cut off, proxy unreachable | Only 1 try when the group has several candidates | Yes |
| Auth, quota, model missing/unavailable, tools not supported, sign-in expired | No | Yes |
| Content moderation refusal | No | No (does not look for a more permissive provider) |
| Context too long | Handed to the compaction flow | No |
| The request itself is wrong, parsing failed, cancelled | No | No |

When the rate-limit wait (`Retry-After`, or, without it, a backoff based on the number of consecutive rate limits) is longer than 5 seconds: if the group still has a next candidate, it does not wait and switches right away; if this is already the last candidate, then if the group is the main model and a fallback is configured, it is handed to the fallback, otherwise it waits as usual and retries. Rate-limit cooldowns are recorded by model name, so when two members have the same model name, after switching it still has to wait out that cooldown before sending the request.

Switching members happens before a request starts. If a switch is needed after streaming has already produced text, the preview in the UI is cleared first; a half-finished answer does not go into the history. Tools that have already run are not redone because the model changed.

## Per-member context and private data

`ModelCaller` already keeps compaction state and usage anchors separately per model; a group only lets it pick by member within one call. Once a member is chosen, the compaction window, the compaction trigger point and the image limit all use that member's own capabilities. The `vision` capability of a main model group is taken from the first member in order: if the primary member cannot see images, screenshots are not turned on, so that the first image entering the history does not permanently exclude the primary member; requests that really carry images are still only sent to members that can see images.

Thinking content and private tool call fields from one provider cannot be sent to another. `ModelCaller` records who produced each assistant message, and when switching members it removes the other providers' `Part.Thinking` and `Part.ToolCall.opaque`. One-off calls that do not go through `ModelCaller` (titling, classification, checks, viewing images) go through `GroupPool.complete`, which strips these fields in one place only when a failover happens.

## Health and cooldown

`ModelHealthRegistry` records, per "provider + model", consecutive failures, when the cooldown ends, and recent latency; it is shared within the process and cleared on restart. Rate limits follow `Retry-After` (30 seconds without it), auth/quota errors cool down for 5 minutes, and other consecutive failures double each time, up to 10 minutes. When a cooldown ends, a single request is let through first, and if it succeeds the member is restored.

Members in cooldown are not considered for selection. When no member is available, `ModelError.GroupUnavailable` is thrown, and the task ends as a model failure with the reason stated.

## Observability

- The usage ledger does not change: each member call is recorded under its own "provider × model × role".
- `ModelReply` in the run record gains `group`; when switching members a `RunEvent.State("model_route", "组 成员A -> 成员B 原因")` is written. Message content is not recorded.
- The group edit screen shows member enabled state and the strategy; the run details show the model that actually answered.

## Out of scope

- No answer merging or voting.
- No conversion of tool schemas across providers.
- No round-robin per request (it would break the prefix cache); weighting is assigned per conversation.
- No parallel racing; the `ModelGroup.raceReadOnly` field is reserved and will be implemented in v3.

## Tests

- `core`: `ModelGroupTest`, `ModelCallerGroupTest`, `FailoverPolicyTest`, `StripForeignPrivateTest`.
- `app`: `ProviderStoreGroupTest` (storage round trip, prune, leaving a group, provider deletion, per-member context).
- The existing `ModelRouterTest`, `AgentLoopLightTest` and `PrefixStabilityTest` keep passing; single-model behaviour does not change.

## Related files

- `core/src/main/kotlin/com/wangzan101/mika/core/model/ModelGroup.kt`: groups, members, strategies, `ModelNeed`, `MemberKey`.
- `core/src/main/kotlin/com/wangzan101/mika/core/agent/ModelPool.kt`: `ModelPool`, `SingleMemberPool`, `GroupPool`, health/stickiness, `FailoverPolicy`.
- `core/src/main/kotlin/com/wangzan101/mika/core/agent/ModelCaller.kt`: routing by member, trying members one by one, preparing the history when switching members.
- `app/src/main/java/com/wangzan101/mika/settings/ProviderStore.kt`: group storage, `RoleChoice.Group`, building the pool in `modelFor`, prune.
- `app/src/main/java/com/wangzan101/mika/settings/ui/models/ModelGroupScreen.kt`: group list and editing.

## Follow-up (v2/v3)

This PR only does v1 (failover, stickiness, health cooldown, the runtime basis for weighting/latency). The items below are **not implemented** and will come in separate PRs for v2/v3:

**v2**

- A member weight input on the group edit screen, so that "weighted" goes from the current per-conversation rotation to real allocation by weight.
- An entry point for editing per-member thinking effort level/cost level (the fields exist, there is just no UI).
- Enforcing group-level limits: the RPM, concurrency and daily token/cost limits in `GroupLimits` are currently only stored, not enforced.
- A group dimension in the usage ledger: it is currently only recorded by "provider × model × role", so the same model inside and outside a group cannot be told apart.
- Finer latency strategy: time to first token, a recent window, configurable exploration rate, half-open probing.
- Optional: persist health/cooldown state to disk, so that known bad members are still avoided after a restart.

**v3**

- Users fill in cost levels/unit prices by hand, exposing cost-first; providers' price lists are not scraped.
- Parallel racing / best-of: only allowed for tool-free, read-only requests, explicitly turned on per group, off by default; it must warn that the same content will be sent to several providers.
- Aggregation/voting: not well defined when tool calls are involved, not recommended; if done, limited to tool-free plain text and off by default.
- Group import/export/templates: only export the group structure and member names, without keys; show the members and a privacy notice before importing.
- Group-level cost budget: depends on cost data.

**Explicitly out of scope**: switching models mid-stream, automatic conversion of tool schemas across providers, treating a content moderation refusal as a reason for failover, and doing chat-screen model switching/thinking effort level/Skill/MCP mounting in the model group PR (see the later PR1/PR2 designs for these).

When resuming, first finish real-device acceptance, upstream review and CI; v2 comes after #288 is merged and stable, and v3 gets a separate design.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
