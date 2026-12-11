#!/usr/bin/env python3
"""Port one upstream commit into the fork by hand, with the translation memory doing the bookkeeping.

The fork does not merge the upstream repository. Each upstream change is read, judged (port, adapt or skip) and
ported on its own as a fork commit. This script takes care of the mechanical part around that judgement:

  start <commit>      turn the files the commit touches back into Chinese (the memory knows how), commit that as a
                      temporary commit, then apply the upstream change on top with a 3-way merge. Conflicts left
                      now come from the fork's own changes: resolve them, `git add`, then run `next`.
  next                commit the merged state as a second temporary commit (all Chinese, the reference for the
                      memory), put the known English back, and list what is left: new Chinese comments and document
                      lines, Chinese documents that have an English twin, new strings of the Korean UI to review.
  finish -m <message> [--no-record]
                      add the fork's notice to the changed upstream files, record the new translations in the memory
                      (unless --no-record), and squash everything since `start` into one commit with <message>.
  abort               drop everything since `start`.
  status              where the current port is.

Between `next` and `finish` you do the part that needs judgement: translate what is left (briefs/), adapt what does
not fit the fork (Korean wording, removed providers, ...), run the tests. The state lives in .git/en-sync-port.json.
"""
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from common import CODE_EXTS, FORK_OWN, ROOT, exists, read, show  # noqa: E402

STATE = os.path.join(ROOT, '.git', 'en-sync-port.json')
if os.path.isfile(os.path.join(ROOT, '.git')):  # a linked worktree: .git is a file that points at the real folder
    with open(os.path.join(ROOT, '.git'), encoding='utf-8') as f:
        STATE = os.path.join(f.read().split(':', 1)[1].strip(), 'en-sync-port.json')


def run(*args, check=True, quiet=False):
    r = subprocess.run(list(args), cwd=ROOT, capture_output=True, text=True)
    if check and r.returncode:
        sys.exit(f'{" ".join(args)} failed:\n{r.stdout}{r.stderr}')
    if not quiet and r.stdout.strip():
        print(r.stdout.rstrip())
    return r


def git(*args, check=True):
    return run('git', *args, check=check, quiet=True).stdout


def tool(script, *args):
    return run(sys.executable, os.path.join(HERE, script), *args, quiet=True).stdout


def load():
    if not os.path.exists(STATE):
        sys.exit('no port in progress (run: port.py start <commit>)')
    with open(STATE, encoding='utf-8') as f:
        return json.load(f)


def save(state):
    with open(STATE, 'w', encoding='utf-8') as f:
        json.dump(state, f, indent=1)


def touched(commit):
    """Paths the commit touches, before and after (a rename gives both)."""
    out = []
    for ln in git('show', '--name-status', '--format=', '-M', commit).split('\n'):
        if ln.strip():
            out += ln.split('\t')[1:]
    return sorted(set(out))


def commit_all(message):
    git('add', '-A')
    git('-c', 'core.hooksPath=/dev/null', 'commit', '-q', '--allow-empty', '--no-verify', '-m', message)
    return git('rev-parse', 'HEAD').strip()


def cmd_start(args):
    if os.path.exists(STATE):
        sys.exit(f'a port is already in progress ({STATE}); finish or abort it first')
    if git('status', '--porcelain'):
        sys.exit('the working tree is not clean')
    commit = git('rev-parse', '--verify', args[0] + '^{commit}').strip()
    base = git('rev-parse', 'HEAD').strip()
    files = touched(commit)
    present = [f for f in files if exists(f)]
    code = [f for f in present if f.endswith(CODE_EXTS)]
    if code:
        print(tool('cmt.py', 'restore', *code).strip())
    print(tool('lines.py', 'restore', *present).strip() if present else 'lines: nothing to restore')
    restored = commit_all(f'en-sync tmp: Chinese back for {commit[:9]}')
    save({'commit': commit, 'base': base, 'restored': restored, 'files': files})
    r = run('git', 'cherry-pick', '--no-commit', '--allow-empty', commit, check=False, quiet=True)
    conflicts = [f for f in git('diff', '--name-only', '--diff-filter=U').split('\n') if f]
    print(f'\nupstream {commit[:9]}: {git("log", "-1", "--format=%s", commit).strip()}')
    if conflicts:
        print('\nconflicts to resolve (the fork changed these places too):')
        for f in conflicts:
            print('  ' + f)
        print('a Chinese document the fork deleted (it has an English twin): keep it deleted with `git rm`, and port the change to '
              'the .en.md if upstream did not\nthen `git add` the files and run: port.py next')
        return
    if r.returncode:
        sys.exit(r.stdout + r.stderr)
    cmd_next([])


def cmd_next(args):
    state = load()
    if git('diff', '--name-only', '--diff-filter=U'):
        sys.exit('unresolved conflicts are left')
    run('git', 'cherry-pick', '--quit', check=False, quiet=True)
    state['picked'] = commit_all(f'en-sync tmp: {state["commit"][:9]} applied in Chinese')
    save(state)
    files = [f for f in state['files'] if exists(f)]
    code = [f for f in files if f.endswith(CODE_EXTS)]
    if code:
        print(tool('cmt.py', 'apply', *code).strip())
    print(tool('lines.py', 'apply', *files).strip() if files else '')
    report(state)


def report(state):
    files = [f for f in state['files'] if exists(f)]
    code = [f for f in files if f.endswith(CODE_EXTS)]
    print('\n== left to do')
    if code:
        print(tool('cmt.py', 'stats', *code).strip())
    print(tool('lines.py', 'stats', *files).strip() if files else '')
    docs = tool('doc.py', 'list').strip()
    print(docs)
    ko = [f for f in files if '/values-ko/' in f]
    added = [ln[1:].strip() for ln in git('diff', state['restored'], state['picked'], '--', *ko).split('\n')
             if ln.startswith('+') and not ln.startswith('+++') and ('<string' in ln or '<item' in ln)] if ko else []
    if added:
        print('\nKorean UI strings added or changed upstream, review the wording:')
        for ln in added:
            print('  ' + ln)
    print('\nthen: translate and adapt, run the tests, and `port.py finish -m "<message>"`')


def cmd_status(args):
    state = load()
    print(json.dumps(state, indent=1))
    if 'picked' in state:
        report(state)


def cmd_finish(args):
    state = load()
    if 'picked' not in state:
        sys.exit('run `port.py next` first')
    if '-m' not in args:
        sys.exit('give the commit message: port.py finish -m "<message>"')
    message = args[args.index('-m') + 1]
    # the notice goes on every changed upstream file that is not a plain copy of upstream's version
    changed = [f for f in git('diff', '--name-only', '--diff-filter=AM', state['base']).split('\n')
               if f and not f.startswith(FORK_OWN) and exists(f) and read(f) != show(state['commit'], f)]
    git('add', '-A')
    if changed:
        print(tool('addnotice.py', *changed).strip())
    files = [f for f in state['files'] if exists(f)]
    print(f'Chinese reference of this port (for a later record): {state["picked"]}')
    if '--no-record' in args:
        print(f'not recorded; later: cmt.py record {state["picked"][:12]} <files> and lines.py record {state["picked"][:12]} <files>')
    if '--no-record' not in args and files:
        code = [f for f in files if f.endswith(CODE_EXTS)]
        if code:
            print(tool('cmt.py', 'record', state['picked'], *code).strip())
        print(tool('lines.py', 'record', state['picked'], *files).strip())
    code = [f for f in files if f.endswith(CODE_EXTS)]
    left = tool('cmt.py', 'stats', *code).split('\n')[0] if code else ''
    if left and not left.startswith('Chinese comments: 0 files'):
        print('warning: ' + left)
    git('add', '-A')
    git('reset', '--soft', state['base'])
    git('-c', 'core.hooksPath=/dev/null', 'commit', '-q', '--no-verify', '-m', message)
    os.remove(STATE)
    print(git('log', '-1', '--stat', '--format=%h %s').strip())


def cmd_abort(args):
    state = load()
    run('git', 'cherry-pick', '--abort', check=False, quiet=True)
    git('reset', '-q', '--hard', state['base'])
    os.remove(STATE)
    print(f'back at {state["base"][:9]}')


if __name__ == '__main__':
    cmds = {'start': cmd_start, 'next': cmd_next, 'finish': cmd_finish, 'abort': cmd_abort, 'status': cmd_status}
    if len(sys.argv) < 2 or sys.argv[1] not in cmds:
        print(__doc__)
        sys.exit(2)
    cmds[sys.argv[1]](sys.argv[2:])
