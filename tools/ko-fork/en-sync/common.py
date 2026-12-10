"""Shared helpers of the English-translation tools (see README.md in this folder)."""
import json
import os
import re
import subprocess

HERE = os.path.dirname(os.path.abspath(__file__))
# EN_SYNC_ROOT and EN_SYNC_MEMORY point the tools at another repository and memory folder (the tests use them).
ROOT = os.environ.get('EN_SYNC_ROOT') or subprocess.run(
    ['git', 'rev-parse', '--show-toplevel'], capture_output=True, text=True, cwd=HERE).stdout.strip()
MEMORY_DIR = os.environ.get('EN_SYNC_MEMORY') or os.path.join(HERE, 'memory')

NOTICE = 'Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.'

HAN = re.compile(r'[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]')
ZH = re.compile(r'[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff\u3000-\u303f\uff01-\uff60\uffe0-\uffee]')
HANGUL = re.compile(r'[\u1100-\u11ff\u3130-\u318f\uac00-\ud7a3]')

# Source files whose comments cmt.py handles; every other translated file is handled line by line (lines.py).
CODE_EXTS = ('.kt', '.kts', '.java', '.aidl', '.c', '.h')
# Files the fork wrote itself (no modification notice), and what the translation never touches (those, plus the Chinese
# README translations kept on purpose).
FORK_OWN = ('docs/ko-fork/', 'tools/ko-fork/')
EXCLUDED = FORK_OWN + ('docs/readme/',)


def git(*args, check=True):
    r = subprocess.run(['git', *args], capture_output=True, cwd=ROOT)
    if check and r.returncode:
        raise SystemExit(f'git {" ".join(args)} failed: {r.stderr.decode("utf-8", "replace").strip()}')
    return r.stdout.decode('utf-8')


def show(rev, rel):
    """The file at a revision, or None when it does not exist there."""
    r = subprocess.run(['git', 'show', f'{rev}:{rel}'], capture_output=True, cwd=ROOT)
    return r.stdout.decode('utf-8') if r.returncode == 0 else None


def path(rel):
    return os.path.join(ROOT, rel)


def rel_of(p):
    """A path given on the command line (relative to the current folder, or absolute) as a path in the repository."""
    return os.path.relpath(os.path.realpath(os.path.abspath(p)), os.path.realpath(ROOT))


def exists(rel):
    return os.path.exists(path(rel))


def read(rel):
    with open(path(rel), encoding='utf-8', newline='') as f:
        return f.read()


def write(rel, text):
    os.makedirs(os.path.dirname(path(rel)) or '.', exist_ok=True)
    with open(path(rel), 'w', encoding='utf-8', newline='') as f:
        f.write(text)


def set_aside(text):
    """(text without the fork's notice, where it was): where is (lines, 'head', index) or (lines, 'tail', number of
    lines after it) or None.

    The notice is the first line of a source file (after a shebang or an XML declaration) or the last line of a Markdown
    file. Taking it out before a file is compared or cut into comment units keeps it from shifting line numbers or from
    joining the comment below it. A notice at the end goes back at the end, however long the text has become."""
    lines = text.split('\n')
    n = len(lines)
    for i in list(range(min(3, n))) + list(range(max(3, n - 4), n)):
        if NOTICE in lines[i]:
            if i < 3:
                return '\n'.join(lines[:i] + lines[i + 1:]), ([lines[i]], 'head', i)
            # at the end of a Markdown file the notice comes with the blank line in front of it
            start = i - 1 if lines[i - 1] == '' else i
            return '\n'.join(lines[:start] + lines[i + 1:]), (lines[start:i + 1], 'tail', n - 1 - i)
    return text, None


def put_back(text, aside):
    if aside is None:
        return text
    lines = text.split('\n')
    block, end, at = aside
    k = min(at, len(lines)) if end == 'head' else max(0, len(lines) - at)
    return '\n'.join(lines[:k] + block + lines[k:])


def read_jsonl(file):
    rows = []
    if os.path.exists(file):
        with open(file, encoding='utf-8') as f:
            rows = [json.loads(ln) for ln in f if ln.strip()]
    return rows


def write_jsonl(file, rows):
    os.makedirs(os.path.dirname(file), exist_ok=True)
    with open(file, 'w', encoding='utf-8', newline='\n') as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + '\n')
