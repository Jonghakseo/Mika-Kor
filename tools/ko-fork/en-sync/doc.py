#!/usr/bin/env python3
"""Translate Chinese Markdown documents to English line by line, through chunk files that translators work on.

The translation keeps the line structure: output line N is the translation of source line N. That makes the result
checkable by a script (same headings, lists, tables, code blocks, code spans and links) and lets lines.py turn a later
change in the Chinese original into the lines it touches.

A document is in scope when it matches lines.DOC_PATTERNS and still has a line to translate: Chinese outside quotes,
backticks and link targets, that is not kept in Chinese on purpose (lines.rule_keep, or recorded as kept). After an
upstream merge, lines.py apply has already translated the lines it knew; the chunks then mix English lines (copied
unchanged) with the Chinese lines that are left.

Commands:
  list [-v]                 documents in scope and how many lines each has to translate
  split <dir> [--han N] [--lines N]
                            cut the documents into chunks of at most N Chinese characters to translate (default 4500)
                            and about N lines (default 150): <dir>/src/<chunk>.md, and write <dir>/manifest.json.
                            A chunk with nothing to translate gets its output right away.
  check <dir> <chunk>       compare <dir>/out/<chunk>.md with <dir>/src/<chunk>.md
  status <dir> [-v]         which chunks are done, missing or failing
  assemble <dir> [names]    write the translated documents into the repository (documents whose chunks all pass)
Afterwards run lines.py record (see README.md).
"""
import collections
import glob
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from common import HAN, HANGUL, ROOT, ZH, git  # noqa: E402
import lines as L  # noqa: E402


def group_of(rel):
    if rel.startswith('docs/dev/'):
        return 'dev'
    if rel.startswith('docs/design/') or rel.startswith('docs/experience/'):
        return 'design'
    if rel.startswith('openspec/'):
        return 'openspec'
    return 'misc'


def slug(rel):
    return rel.replace('/', '__')


def read_lines(file):
    text = open(file, encoding='utf-8').read()
    lines = text.split('\n')
    if text.endswith('\n'):
        lines = lines[:-1]
    return lines


def plan(rel, lines, recs_by_target):
    """(indices to translate, indices kept in Chinese on purpose) of one document."""
    rec = recs_by_target.get(rel) or {}
    kept_hashes = set(rec.get('keep', []))
    known = {e for _, _, e in rec.get('pairs', [])}
    # kept on purpose, and translated lines that still show some Chinese (a link text, a gloss): both are copied unchanged
    keep = L.rule_keep(rel, lines) | {i for i, ln in enumerate(lines)
                                      if ZH.search(ln) and (L.digest(ln) in kept_hashes or ln in known)}
    todo = [i for i, ln in enumerate(lines)
            if L.untranslated(ln, True) and not HANGUL.search(ln) and i not in keep and ln not in known]
    return todo, keep


def scope():
    """[(path, target, lines, todo, keep)] of the documents that still have lines to translate."""
    recs = L.load()
    by_target = {L.target(r): r for r in recs.values() if not r.get('whole')}
    tracked = set(git('ls-files').split('\n')) | set(git('ls-files', '--others', '--exclude-standard').split('\n'))
    found = []
    for p in L.DOC_PATTERNS + sorted(set(L.RENAME.values())):
        for f in sorted(glob.glob(os.path.join(ROOT, p), recursive=True)):
            rel = os.path.relpath(f, ROOT)
            if rel not in tracked or rel in L.TWINS or rel in L.STRIP or any(x[0] == rel for x in found):
                continue
            if rel.endswith('.en.md') and rel not in L.RENAME.values():
                continue
            lines = read_lines(f)
            todo, keep = plan(rel, lines, by_target)
            if todo:
                found.append((rel, L.RENAME.get(rel, rel), lines, todo, keep))
    return found


FENCE = re.compile(r'^\s*(```|~~~)')
HEADING = re.compile(r'^#{1,6}\s')


def cmd_list(args):
    found = scope()
    by = collections.Counter()
    for rel, _, lines, todo, _ in found:
        by[group_of(rel)] += len(todo)
        if '-v' in args:
            print(f'{len(todo):6d}  {rel}')
    print(f'{len(found)} documents, {sum(len(x[3]) for x in found)} lines to translate; by group: {dict(by)}')


def cmd_split(args):
    out_dir = os.path.abspath(args[0])
    budget = int(args[args.index('--han') + 1]) if '--han' in args else 4500
    max_lines = int(args[args.index('--lines') + 1]) if '--lines' in args else 150
    os.makedirs(os.path.join(out_dir, 'src'), exist_ok=True)
    os.makedirs(os.path.join(out_dir, 'out'), exist_ok=True)
    manifest = []
    for rel, target, lines, todo, keep in scope():
        text = open(os.path.join(ROOT, rel), encoding='utf-8').read()
        todo = set(todo)
        chunks, cur, han, fenced = [], [], 0, False
        for i, ln in enumerate(lines):
            is_fence = bool(FENCE.match(ln))
            # a chunk may end before a heading, after a blank line, or before any line that starts at column 0
            # (a top-level list item or paragraph); never inside a code fence or between a list item and its children
            boundary = (not fenced) and cur and (HEADING.match(ln) or (lines[cur[-1]].strip() == '' and ln.strip() != '')
                                                 or (ln[:1] not in (' ', '\t', '') and not ln.startswith('|')))
            if boundary and ((han >= budget * 0.7 and HEADING.match(ln)) or han >= budget or len(cur) >= max_lines):
                chunks.append(cur)
                cur, han = [], 0
            cur.append(i)
            if i in todo:
                han += len(HAN.findall(ln))
            if is_fence:
                fenced = not fenced
        if cur:
            chunks.append(cur)
        ids = []
        for n, ch in enumerate(chunks, 1):
            cid = f'{slug(rel)}.{n:02d}'
            body = '\n'.join(lines[i] for i in ch) + '\n'
            with open(os.path.join(out_dir, 'src', cid + '.md'), 'w', encoding='utf-8', newline='\n') as f:
                f.write(body)
            work = [i for i in ch if i in todo]
            if not work:  # nothing to translate here: the output is the source
                with open(os.path.join(out_dir, 'out', cid + '.md'), 'w', encoding='utf-8', newline='\n') as f:
                    f.write(body)
            ids.append({'id': cid, 'lines': len(ch), 'todo': len(work), 'han': sum(len(HAN.findall(lines[i])) for i in work),
                        'keep': [k + 1 for k, i in enumerate(ch) if i in keep and ZH.search(lines[i])]})
        manifest.append({'path': rel, 'target': target, 'group': group_of(rel), 'trailing_nl': text.endswith('\n'), 'chunks': ids})
    with open(os.path.join(out_dir, 'manifest.json'), 'w', encoding='utf-8') as f:
        json.dump(manifest, f, ensure_ascii=False, indent=1)
    n = sum(len(m['chunks']) for m in manifest)
    work = sum(1 for m in manifest for c in m['chunks'] if c['todo'])
    big = max((c['han'] for m in manifest for c in m['chunks']), default=0)
    print(f'{len(manifest)} documents -> {n} chunks, {work} with lines to translate (largest {big} Chinese characters)')


QUOTED = re.compile(r'`[^`\n]*`|"[^"\n]*"|“[^”\n]*”')
CODE_SPAN = re.compile(r'`[^`\n]+`')
LINK_TARGET = re.compile(r'\]\(([^)\s]+)[^)]*\)')
HTML_COMMENT = re.compile(r'<!--.*?-->')
URL = re.compile(r'https?://[^\s)>\]`"\'，。；、）】」]*[^\s)>\]`"\'，。；、）】」.,;:!?]')
LIST_MARK = re.compile(r'^(\s*)([-*+]|\d+[.)])(\s+)(\[[ xX]\]\s+)?')
HARD_COUNT = re.compile(
    r'\d+\s*多?\s*(份|个|道|家)\s*(内置)?\s*(App|app|网站|站点|技能|工具|服务商|预设|(真机)?评测题)'
    r'|\b\d+\+?\s+(built-in\s+)?(apps?|websites?|sites?|skills?|tools?|providers?|presets?|(on-device\s+)?eval\s+tasks?)\b', re.I)
COUNT_OK = '<!-- count-ok -->'


def pipes(s):
    return len(re.findall(r'(?<!\\)\|', CODE_SPAN.sub('', s)))


def check_lines(src, out, keep=()):
    """-> list of 'line N: problem'. `keep`: 1-based line numbers that stay Chinese on purpose."""
    msgs = []
    if len(src) != len(out):
        return [f'the output has {len(out)} lines, the source has {len(src)} (output line N must translate source line N; '
                f'do not merge, split, add or drop lines)']
    keep = set(keep)
    fenced = False
    for i, (s, t) in enumerate(zip(src, out), 1):
        def bad(m):
            msgs.append(f'line {i}: {m}')
        if FENCE.match(s):
            fenced = not fenced
            if t != s:
                bad('a code fence line must be copied unchanged')
            continue
        if i in keep:
            if t != s:
                bad('this line stays in Chinese on purpose (a name the app matches, or a quoted legal text): copy it unchanged')
            continue
        if not ZH.search(s) or HANGUL.search(s):
            if t != s:
                bad('this line has no Chinese (or is Korean) and must be copied unchanged')
            continue
        if not t.strip():
            bad('empty translation')
            continue
        if len(s) - len(s.lstrip()) != len(t) - len(t.lstrip()) or s[:len(s) - len(s.lstrip())] != t[:len(t) - len(t.lstrip())]:
            bad('leading whitespace changed')
        left = ZH.findall(QUOTED.sub('', LINK_TARGET.sub('', t)))
        if left:
            bad(f'Chinese text or full-width punctuation left outside quotes/backticks: {"".join(left)[:40]}')
        han = len(HAN.findall(s))
        if han >= 20 and len(t.strip()) < han:
            bad(f'translation looks truncated ({han} Chinese characters became {len(t.strip())} characters)')
        if fenced:
            continue
        hs, ht = HEADING.match(s), HEADING.match(t)
        if bool(hs) != bool(ht) or (hs and s.split()[0] != t.split()[0]):
            bad('heading marker changed')
        ls, lt = LIST_MARK.match(s), LIST_MARK.match(t)
        if bool(ls) != bool(lt) or (ls and (ls.group(2)[-1] != lt.group(2)[-1] or bool(ls.group(4)) != bool(lt.group(4)))):
            bad('list marker changed')
        if s.lstrip().startswith('>') != t.lstrip().startswith('>'):
            bad('blockquote marker changed')
        if s.lstrip().startswith('|') and pipes(s) != pipes(t):
            bad(f'table row has {pipes(t)} column separators, the source has {pipes(s)}')
        for name, rx in (('code span', CODE_SPAN), ('link target', LINK_TARGET), ('HTML comment', HTML_COMMENT), ('URL', URL)):
            want = collections.Counter(m for m in rx.findall(s) if not ZH.search(m))
            have = collections.Counter(rx.findall(t))
            for tok, cnt in want.items():
                if have[tok] < cnt:
                    bad(f'lost {name}: {tok}')
        if COUNT_OK not in t and HARD_COUNT.search(t) and not HARD_COUNT.search(s):
            bad(f'"{HARD_COUNT.search(t).group(0)}" reads as a hard-coded count of things that change; write the number as a word '
                f'(two, three) or rephrase')
    return msgs


def load_manifest(out_dir):
    with open(os.path.join(out_dir, 'manifest.json'), encoding='utf-8') as f:
        return json.load(f)


def keep_of(manifest, cid):
    return next((c.get('keep', []) for m in manifest for c in m['chunks'] if c['id'] == cid), [])


def check_chunk(out_dir, cid, manifest=None):
    src = read_lines(os.path.join(out_dir, 'src', cid + '.md'))
    op = os.path.join(out_dir, 'out', cid + '.md')
    if not os.path.exists(op):
        return None
    return check_lines(src, read_lines(op), keep_of(manifest or load_manifest(out_dir), cid))


def cmd_check(args):
    out_dir = os.path.abspath(args[0])
    cid = args[1][:-3] if args[1].endswith('.md') else args[1]
    msgs = check_chunk(out_dir, cid)
    if msgs is None:
        print(f'{cid}: output file is missing: {os.path.join(out_dir, "out", cid + ".md")}')
        sys.exit(1)
    for m in msgs[:60]:
        print(m)
    if len(msgs) > 60:
        print(f'... and {len(msgs) - 60} more')
    print(f'{cid}: ' + ('OK' if not msgs else f'{len(msgs)} problems'))
    sys.exit(1 if msgs else 0)


def cmd_status(args):
    out_dir = os.path.abspath(args[0])
    manifest = load_manifest(out_dir)
    ok = missing = failing = 0
    for m in manifest:
        for c in m['chunks']:
            r = check_chunk(out_dir, c['id'], manifest)
            if r is None:
                missing += 1
                if '-v' in args:
                    print('MISSING', c['id'])
            elif r:
                failing += 1
                print('FAILING', c['id'], len(r))
            else:
                ok += 1
    print(f'chunks: {ok} ok, {failing} failing, {missing} missing')


def cmd_assemble(args):
    out_dir = os.path.abspath(args[0])
    only = [a for a in args[1:] if not a.startswith('--')]
    manifest = load_manifest(out_dir)
    done = skipped = 0
    for m in manifest:
        if only and m['group'] not in only and m['path'] not in only:
            continue
        results = [check_chunk(out_dir, c['id'], manifest) for c in m['chunks']]
        if any(r is None or r for r in results):
            skipped += 1
            print('NOT READY', m['path'])
            continue
        out_lines = []
        for c in m['chunks']:
            out_lines += read_lines(os.path.join(out_dir, 'out', c['id'] + '.md'))
        with open(os.path.join(ROOT, m['target']), 'w', encoding='utf-8', newline='\n') as f:
            f.write('\n'.join(out_lines) + ('\n' if m['trailing_nl'] else ''))
        if m['target'] != m['path']:
            os.remove(os.path.join(ROOT, m['path']))
        done += 1
    print(f'assembled {done} documents, {skipped} not ready')


if __name__ == '__main__':
    cmds = {'list': cmd_list, 'split': cmd_split, 'check': cmd_check, 'status': cmd_status, 'assemble': cmd_assemble}
    if len(sys.argv) < 2 or sys.argv[1] not in cmds:
        print(__doc__)
        sys.exit(2)
    cmds[sys.argv[1]](sys.argv[2:])
