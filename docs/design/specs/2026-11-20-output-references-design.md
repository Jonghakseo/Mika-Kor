# Output references

> Implemented: 2026-11-20, commits 843f76869 and 7edc0747f (the "Current state" below describes the situation at that time).

## Intent

The model produces files in the sandbox's `/workspace` (charts, reports, audio, screenshots and so on), but currently:

- they cannot be shown to or tapped by the user directly in the chat: the only way is `share_file`, which copies them to "Download/Mika", and the user has to go find them in the folder;
- to refer to them again in later turns, the model has to remember the `/workspace/...` path itself, from memory, which is unreliable.

"Attachments the user brings" have long had this treatment (the `附件:/workspace/inbox/...` line plus the `AttachmentMessage` card on the chat screen). The gap is the "model output" half.

## Goal

Give "what the model produces" the same "referable, and viewable/tappable in the chat" treatment as "attachments the user brings".

## Non-goals

- No URL scheme (nothing like `mika://`).
- No cross-conversation persistence: workspaces are isolated by conversation ID and cleared when the conversation ends (already the case today).
- No change to the sandbox security boundary (path normalization and link-escape blocking as before).

## Current state (confirmed)

- `/workspace` is divided by "conversation ID" (`workspace: () -> String` in `TaskTools`, with the comment "workspace of this task (conversation ID)", default `"default"`).
- Input attachments go through `AttachmentLines` (the `附件:/workspace/...` text line) plus `AttachmentMessage` rendering on the chat screen.
- `share_file` copies the file to the host's "Download/Mika" and returns `savedAs` (a name, not a renderable reference).
- Assistant replies are Markdown (rendered by `MarkdownText`), but the renderer does not recognize `/workspace/...` images/links.

## Approach

Reuse the `/workspace` path itself as the "output reference" instead of inventing a format. Three small pieces:

1. **Rendering**: the chat screen's Markdown rendering recognizes `/workspace/...`: images/audio inline, ordinary files drawn as file cards (reusing `AttachmentMessage`).
2. **Prompt**: tell the model "a file written to `/workspace`, written out as a Markdown image/link, will render in the chat", and to prefer this over `share_file` when showing something.
3. **Tool results**: output-producing tools make the `/workspace/...` path explicit in their results (mostly already the case; just make it uniform).

## Decisions

- Reference = the `/workspace/...` path itself, not a URL scheme and not a new text-line convention (assistant replies are already Markdown).
- Conversation-scoped: reuse the existing "divided by conversation ID", cleared when the conversation ends.
- The rendering layer reuses `AttachmentMessage`: images/audio inline, ordinary files drawn as cards.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
