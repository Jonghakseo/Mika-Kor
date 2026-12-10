# Sandbox scripts

Skills and site knowledge can carry scripts, placed under `scripts/` in their own directories. After packaging, these directories appear under `/opt/mika/skills/` in the sandbox,
and are run in the sandbox by `run_bundled_script`. Parameters:

- `source`: the directory the script is in, that is, the `scriptSource` given in the result of `knowledge_read` or `skill_read`, for example `skills/documents`;
- `script`: the path of the script within the directory, for example `scripts/extract_pdf.py`;
- `args`: an array of arguments (at most 50), passed to the script as is, without going through a shell;
- `timeoutSec`: the time limit, 1–600 seconds, default 60.

The interpreter is chosen by extension: `.py` uses python3, `.mjs` and `.js` use node, `.cjs` also uses node, `.sh` uses sh, `.bash` uses bash (`ScriptManifest.interpreterFor`).

## Imported skills

Skills imported from elsewhere (see "Importing skills from elsewhere" in `architecture.md`) are synced to `/opt/mika/skills/imported/<name>/`, and `source` is written as `imported/<name>`.
They are stored as is and do not come with a manifest of their own, so Mika generates one for them on import (`SkillDeps.manifest`; it is placed only in the sandbox copy, and the original text is left untouched):

- The interpreter is chosen by extension; for files without an extension, the shebang is checked (python, node, bash, sh). It is written in the `interpreter` field of the manifest entry.
- Dependencies are scanned from the scripts: Python imports (excluding the standard library and modules shipped with the skill, and mapping common import names to pip names, such as `PIL` → `pillow`), `requirements.txt`, the dependencies in `package.json`, JS `require` / `import`, and commands mentioned in the body text (such as `markitdown`, `bash`). They are written as `apk:<package>`, `py:<pip name>=<import name>`, `npm:<package>`.
- They are installed the first time any script of the skill is run: `apk add`, preferring the Alpine `py3-<name>` package when one exists, and `pip install --break-system-packages` for the rest; npm packages are installed in `/opt/mika/node_modules`, which can be found by searching upwards from the skill directory. What has been installed is recorded in the process and is not installed again within this run; if something cannot be installed, Mika says what is missing. Installing needs network access, and this is unrelated to "Allow scripts to go online".


There is currently one script in the repository:

| Script | Location | What it does | What it needs |
|---|---|---|---|
| `scripts/extract_pdf.py` | `skills/documents/` | Extracts text from text-based PDFs; can work by page, show metadata, and write to a file; scanned documents are not handled | Alpine package `py3-pypdf` |

All the locations above are under `core/src/main/resources/`. Every script supports `--help`, exits with a non-zero status on error, and writes a one-sentence reason to standard error.

## `scripts/manifest.json`

Every directory with scripts has a `scripts/manifest.json`, which is an array with one entry per script:

```json
[
  {"file": "scripts/extract_pdf.py", "runnable": true, "needs": ["apk:py3-pypdf"]}
]
```

- `file`: the path of the script relative to that directory; entries that are not a relative path within the directory are dropped.
- `runnable`: whether it can run in the sandbox. A script with `false` is only there to explain what is missing, and `run_bundled_script` refuses it.
- `reason`: optional, the reason given when `runnable` is `false`.
- `needs`: the list of dependencies. `apk:<package name>` means this Alpine package is needed (it must be in `SANDBOX_PACKAGES`); `net` means network access is needed.
- `network`: whether network access is needed. If it is `true` and "Allow scripts to go online" under Settings > Advanced is off (off by default), `run_bundled_script` refuses to run it and prompts the user to turn it on.

Parsing and the decision on "whether it can run at this moment" are in `core/.../knowledge/ScriptManifest.kt`; `BundledScriptsManifestTest` checks that the manifests, the scripts mentioned in the docs, and the script files match.

## Runtime environment

The sandbox is based on Alpine 3.22. `SANDBOX_PACKAGES` (`core/.../cap/sandbox/SandboxPackages.kt`) lists the packages bundled with the APK, and the full list there is authoritative. Roughly, they fall into these groups: the Python and Node runtimes (together with packaging tools such as pip and npm); packages for handling documents and images (such as py3-pypdf used by the PDF text extraction script, poppler-utils, py3-pillow, and Chinese fonts); common command-line tools (such as curl, zip, git, jq); and tzdata, which lets commands handle local time in the phone's current time zone.
These packages are installed at build time into the runtime environment bundled with the APK (`tools/sandbox/build-runtime.py`, see `tools/sandbox/README.md`); when the packages change, the version of the runtime environment changes with them, and it is unpacked again automatically when it starts on the phone.

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
