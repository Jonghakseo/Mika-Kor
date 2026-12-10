# Feishu messages (capability pack example)

```
manifest.json         P1a: skills only, can be installed directly
manifest.full.json    P1b: adds the send tool (webhook); currently rejected with only_skills_supported
skills/feishu/SKILL.md
scripts/send.py       tool script: POSTs to a Feishu custom bot webhook
build.py              builds the zip (uses only the Python standard library)
```

## Build

```bash
python plugins/examples/com.example.feishu/build.py
# build only the skill version:
python plugins/examples/com.example.feishu/build.py --only skill
```

Zip entries always use `/` and contain only the manifest, `skills/` and (for the tool version) `scripts/`.

## Behavior after installation

### P1a (skills)

- The plugin skill name is `com.example.feishu/feishu`; `skill_read` can be given `plugin:com.example.feishu/feishu`.
- After the plugin is disabled, it can no longer be found in the next task; uninstalling deletes the skill.

### P1b (tools)

- `send` in the manifest becomes `mcp_com_example_feishu__send`, and its risk goes through the existing approval as `external`.
- Script convention: P1b writes the argument JSON to the temporary file that `MIKA_PLUGIN_ARGS` points to, and the script prints JSON as its last line of output.
- Without the `network` permission it cannot access the network; with the permission it goes through Mika's global proxy.

### P3 (secret)

- Proper use should put the webhook/secret into the plugin settings (`secrets.bin`) and have the script read it from `MIKA_PLUGIN_SECRETS`, instead of putting the webhook in the tool arguments every time. The current argument approach is only a transition for the P1b phase.

## Verifying the tool script by hand

```bash
echo '{"webhook":"https://open.feishu.cn/open-apis/bot/v2/hook/xxx","text":"来自 Mika 的测试"}' \
  | python plugins/examples/com.example.feishu/scripts/send.py
```

A real webhook really sends the message; confirm the target and the content first. The script does not print the webhook/secret, and on failure its last line is `{"ok": false, "error": ...}`.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
