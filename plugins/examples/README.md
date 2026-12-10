# Plugin examples

Both examples use Feishu, and each corresponds to one of the two forms of the plugin system:

| Folder | Form | What it can do now | Depends on |
|---|---|---|---|
| [`com.example.feishu/`](com.example.feishu/) | capability pack | `manifest.json` is a pure skill plugin and can be installed with P1a; `manifest.full.json` adds a webhook tool and waits for P1b | P1a (skills); P1b (tools), P3 (secret) |
| [`com.example.feishu-connector/`](com.example.feishu-connector/) | connector (external connector) | Only a P4 manifest sample, showing the install instructions / command / status fields; runs no code inside the app | P4, and the official Feishu connector PR #160 being merged |

## Relation to the official Feishu connector

The official Feishu connector runs on a computer (`mika-feishu` / `/api/v1`) and turns Feishu direct messages into Mika tasks, then sends the results back to Feishu. Per the spec, it is a `kind: "connector"` and **does not move code into the app** (corresponding to phase P4 of the plugin plan).

`com.example.feishu/` is the other route: a capability pack installed in the app that provides Feishu operation skills and can optionally send messages directly through a custom bot webhook. The two can coexist:

- Direct messages come in through the connector on the computer;
- "Send one proactively" cases such as scheduled reminders and group notifications use the webhook tool in the capability pack;
- Reading and replying to messages still goes through the Feishu app on the phone or the connector.

## Installing the skill version (currently P1a)

1. Build the zip:

   ```bash
   python plugins/examples/com.example.feishu/build.py
   ```

   The output is at `plugins/examples/com.example.feishu/dist/com.example.feishu-skill-0.1.0.zip`.

2. In the app, open Settings > Advanced > Plugins > Install plugin and choose this zip.
3. Once enabled, in the next task `skill_search` can find `com.example.feishu/feishu` and `skill_read` can read it, and the body is preceded by a "third-party plugin skill" marker.

## Tool version (waiting for P1b)

`build.py` also builds `com.example.feishu-full-0.2.0.zip`, whose manifest has `tools`/`permissions`. **The current P1a rejects installing it with `only_skills_supported`, which is expected**; the `mcp_com_example_feishu__send` tool appears only after P1b is merged.

## Connector sample (waiting for P4)

`installDocs`/`command`/`statusApi` in `com.example.feishu-connector/manifest.json` follow the planned P4 shape; once PR #160 is merged, they must be corrected according to its actual `docs/feishu.en.md` and `/api/v1`. The P1a/P1b validators currently accept only `kind: "capability"`, so it cannot be installed either.

## Security conventions

- Neither skills nor tools may change the app's global settings, models/keys, personal skills or other plugins' data.
- Webhooks and secrets should not be written into logs or conversations; the example tool reads them from parameters, and P3 will change this to a plugin secret.
- The example only calls Feishu's official custom bot domain; the script does not retry and does not follow arbitrary redirects.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
