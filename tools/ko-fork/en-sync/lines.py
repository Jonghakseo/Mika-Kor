#!/usr/bin/env python3
"""Line-for-line translations: the documents, and the non-Kotlin files (scripts, XML, YAML, web assets ...) whose
Chinese comments were translated in place. Line N of the English file translates line N of the Chinese file.

memory/lines.jsonl, grouped by file:
  {"f": <Chinese path>, "t": <English path, only when it differs>, "keep": [<hash of a Chinese line kept as it is>, ...]}
  {"f": <Chinese path>, "i": <line index>, "zh": <Chinese line>, "en": <English line>}     every line that differs
  {"f": <path>, "whole": "strip" | "text", "zh": <Chinese text>, "en": <English text>}  a file that is not line for line
Line indices and texts leave out the fork's notice line. A "strip" file was written in English and Chinese side by side
and only lost its Chinese half; a "text" file was translated freely (bilingual issue forms reduced to English).

Commands (run from anywhere inside the repository):
  record <rev> [paths]   learn the files that differ between <rev> (Chinese) and the working tree (English)
  restore [paths]        English -> Chinese (before merging the upstream repository)
  apply [paths]          Chinese -> English for every line the memory knows (after the merge); prints what is left
  stats [paths]          lines still to translate, and Chinese documents that have an English twin
  accept <paths>         the Chinese lines these files have now stay Chinese on purpose: stats stops reporting them
"""
import collections
import fnmatch
import hashlib
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from common import (CODE_EXTS, EXCLUDED, MEMORY_DIR, ZH, exists, git, path, put_back, read,  # noqa: E402
                    read_jsonl, rel_of, set_aside, show, write, write_jsonl)

MEMORY = os.path.join(MEMORY_DIR, 'lines.jsonl')

# Documents translated line by line (doc.py works on the ones that still have lines to translate).
DOC_PATTERNS = ['docs/dev/*.md', 'docs/design/specs/**/*.md', 'docs/design/plans/**/*.md', 'docs/design/acceptance/**/*.md',
                'docs/experience/**/*.md', 'openspec/changes/**/*.md', 'eval/README.md', 'tools/sandbox/README.md',
                'tools/i18n/README.md', 'plugins/examples/README.md', 'plugins/examples/com.example.feishu/README.md',
                'app/libs/README.md', 'licenses/THIRD_PARTY_NOTICES.md', 'docs/granted-folders.md']
# A document that only existed in Chinese; its English version follows the naming of the other user documents.
RENAME = {'docs/granted-folders.md': 'docs/granted-folders.en.md'}
# Written in English and Chinese side by side: the Chinese half is dropped instead of translated.
STRIP = {'tools/i18n/README.md'}
# Chinese twins of documents that exist in English: deleted, not translated.
TWINS = {'docs/dev/README.md', 'docs/dev/knowledge-format.md', '.github/CONTRIBUTING.zh-CN.md'}
# Chinese that is not translated, whatever new files appear there: text the app or the model reads (prompts, knowledge,
# skills, golden copies of prompts in tests) and the UI mock-ups. stats does not report files here unless recorded.
IGNORE = ['core/src/main/resources/**', '*/src/test/resources/prompt-surface/**', 'docs/design/prototypes/**',
          'plugins/**/skills/**', 'plugins/*/docs/**', 'eval/tasks/**']
# Files whose Chinese lines the stats command looks at.
TEXT_EXTS = ('.md', '.py', '.sh', '.js', '.mjs', '.ts', '.css', '.html', '.xml', '.yml', '.yaml', '.properties', '.txt',
             '.conf', '.toml', '.cfg', '.ini', '.pro', '.gitignore', '.gitattributes')

WINDOW = 400  # how far a line may have moved and still be found


def doc_pattern(rel):
    for p in DOC_PATTERNS:
        if fnmatch.fnmatchcase(rel, p) and ('**' in p or '/' not in rel[len(p.split('*')[0]):]):
            return True
        if '**/' in p and fnmatch.fnmatchcase(rel, p.replace('**/', '')):
            return True
    return False


def is_doc(rel):
    return rel.endswith('.md')


def ignored(rel):
    return any(fnmatch.fnmatchcase(rel, p) for p in IGNORE)


def in_scope(rel):
    """A file whose Chinese lines are translated line for line (an English .en.md document is not: it has no Chinese)."""
    if rel.endswith(CODE_EXTS) or rel.startswith(EXCLUDED):
        return False
    return doc_pattern(rel) and not rel.endswith('.en.md') if is_doc(rel) else True


def digest(line):
    return hashlib.sha1(line.encode('utf-8')).hexdigest()[:12]


QUOTED = re.compile(r'`[^`\n]*`|"[^"\n]*"|“[^”\n]*”')
LINK_TARGET = re.compile(r'\]\(([^)\s]+)[^)]*\)')
# a comment line (or a trailing comment) in a script, XML/HTML, YAML, CSS or JS file
COMMENT_LIKE = re.compile(r'^\s*(#|//|/\*|\*|<!--)|\s(#|//)\s')


def untranslated(line, doc):
    """A line that still needs a translation. In a document: Chinese outside quotes, backticks and link targets.
    Elsewhere only comments are translated: a comment with Chinese outside quotes (Python docstrings are not seen)."""
    if doc:
        return bool(ZH.search(QUOTED.sub('', LINK_TARGET.sub('', line))))
    m = COMMENT_LIKE.search(line)
    return bool(m) and bool(ZH.search(QUOTED.sub('', line[m.start():])))


def rule_keep(rel, lines):
    """Indices of lines that stay Chinese by rule, whatever the records say."""
    if rel != 'licenses/THIRD_PARTY_NOTICES.md':
        return set()
    # The licenses screen matches these headings with its entry names (LicensesTest.everyNoticeEntryShown).
    keep = {i for i, ln in enumerate(lines) if ln.startswith('## ')}
    # The Chinese original of the FunASR model license is a legal text: it is quoted, not translated.
    start = next((i for i, ln in enumerate(lines) if ln.strip() == 'FunASR 模型开源协议'), None)
    if start is not None:
        end = next((j for j in range(start, len(lines)) if lines[j].strip().startswith('```')), len(lines))
        keep |= set(range(start, end))
    return keep


def strip_chinese_half(text):
    """tools/i18n/README.md: drop the Chinese paragraphs and the Chinese half of "English / 中文" headings."""
    han = re.compile(r'[\u4e00-\u9fff]')
    out, fenced = [], False
    for ln in text.split('\n'):
        if re.match(r'^\s*(```|~~~)', ln):
            fenced = not fenced
            out.append(ln)
            continue
        if not fenced and ln.startswith('#') and ' / ' in ln and han.search(ln):
            out.append(ln.split(' / ')[0].rstrip())
            continue
        if not fenced and han.search(ln):
            continue
        if ln.strip() == '' and out and out[-1].strip() == '':
            continue
        out.append(ln)
    return '\n'.join(out)


# ---- memory --------------------------------------------------------------------------------------------------------

def load():
    recs = {}
    for r in read_jsonl(MEMORY):
        rec = recs.setdefault(r['f'], {'f': r['f'], 'pairs': [], 'keep': []})
        if 'whole' in r:
            rec.update(whole=r['whole'], zh=r['zh'], en=r['en'])
        elif 'i' in r:
            rec['pairs'].append((r['i'], r['zh'], r['en']))
        else:
            rec['keep'] = r.get('keep', [])
            if r.get('t'):
                rec['t'] = r['t']
    for rec in recs.values():
        rec['pairs'].sort()
    return recs


def save(recs):
    rows = []
    for f in sorted(recs):
        rec = recs[f]
        if rec.get('whole'):
            rows.append({'f': f, 'whole': rec['whole'], 'zh': rec['zh'], 'en': rec['en']})
            continue
        head = {'f': f}
        if rec.get('t'):
            head['t'] = rec['t']
        head['keep'] = sorted(rec['keep'])
        rows.append(head)
        rows += [{'f': f, 'i': i, 'zh': z, 'en': e} for i, z, e in rec['pairs']]
    write_jsonl(MEMORY, rows)


def target(rec):
    return rec.get('t', rec['f'])


def selected(recs, paths):
    if not paths:
        return [recs[f] for f in sorted(recs)]
    want = [rel_of(p).rstrip('/') for p in paths]
    return [r for f, r in sorted(recs.items())
            if any(x == w or x.startswith(w + '/') for w in want for x in (f, target(r)))]


# ---- record --------------------------------------------------------------------------------------------------------

def cmd_record(args):
    rev, paths = args[0], args[1:]
    recs = load()
    renamed = {target(r): f for f, r in recs.items() if target(r) != f}
    todo = []  # (Chinese path, English path, path of the old version at <rev>)
    for ln in git('diff', '--name-status', '--no-renames', rev, '--', *(paths or ['.'])).split('\n'):
        if not ln.strip():
            continue
        st, rel = ln.split('\t', 1)
        if st == 'D' and rel in RENAME and exists(RENAME[rel]):
            todo.append((rel, RENAME[rel], rel))
        elif st == 'M' and rel in renamed:  # a renamed document fixed by hand
            todo.append((renamed[rel], rel, rel))
        elif st == 'M' and in_scope(rel):
            todo.append((rel, rel, rel))
    lined = whole = 0
    for f, t, at_rev in todo:
        old = show(rev, at_rev)
        if old is None:
            continue
        # <rev> may already hold translations made before (a file translated in two rounds, or a translation fixed by
        # hand): turn those back first, so that the new record covers every translated line of the file
        zh = restored_text(recs[f], set_aside(old)[0]) if f in recs else set_aside(old)[0]
        if not ZH.search(zh):
            continue
        en, _ = set_aside(read(t))
        zl, el = zh.split('\n'), en.split('\n')
        while len(el) > len(zl) and len(el) >= 2 and el[-1] == '' and el[-2] == '':  # the blank line before a Markdown notice
            el.pop()
        if f in STRIP or len(zl) != len(el):
            kind = 'strip' if f in STRIP else 'text'
            recs[f] = {'f': f, 'whole': kind, 'zh': zh, 'en': en, 'pairs': [], 'keep': []}
            if kind == 'text':
                print(f'not line for line ({len(zl)} -> {len(el)} lines), recorded as a whole file: {t}')
            whole += 1
            continue
        rec = {'f': f, 'pairs': [(i, z, e) for i, (z, e) in enumerate(zip(zl, el)) if z != e],
               'keep': sorted({digest(z) for z, e in zip(zl, el) if z == e and ZH.search(z)})}
        if t != f:
            rec['t'] = t
        recs[f] = rec
        lined += 1
    recs = {f: r for f, r in recs.items() if exists(target(r)) or exists(f)}
    save(recs)
    n = sum(len(r['pairs']) for r in recs.values())
    print(f'record: {lined} files line for line, {whole} whole files; memory: {len(recs)} files, {n} translated lines')


# ---- restore and apply ---------------------------------------------------------------------------------------------

def place(lines, edits):
    """For each (index, old, new) in order, replace the line `old` with `new`, looking for it near its index (lines may
    have moved). -> (mask of the replaced lines, the edits whose line was not found)."""
    done = [False] * len(lines)
    off = 0
    missed = []
    for i, old, new in edits:
        p = i + off
        hit = None
        for d in range(WINDOW + 1):
            for q in ((p,) if d == 0 else (p - d, p + d)):
                if 0 <= q < len(lines) and not done[q] and lines[q] == old:
                    hit = q
                    break
            if hit is not None:
                break
        if hit is None:
            missed.append((i, old, new))
            continue
        lines[hit] = new
        done[hit] = True
        off = hit - i
    return done, missed


def restored_text(rec, body):
    """[body] (a version of the file without the notice) with the translated lines of [rec] turned back into Chinese."""
    if rec.get('whole'):
        return rec['zh'] if body == rec['en'] else body
    lines = body.split('\n')
    place(lines, [(i, e, z) for i, z, e in rec['pairs']])
    return '\n'.join(lines)


def cmd_restore(args):
    recs = load()
    files = missed_total = 0
    for rec in selected(recs, args):
        f, t = rec['f'], target(rec)
        if not exists(t):
            if not exists(f):
                print(f'missing, nothing to restore: {t}')
            continue
        body, aside = set_aside(read(t))
        if rec.get('whole'):
            if body != rec['en']:
                if body != rec['zh']:
                    print(f'changed since it was recorded, restore it by hand (the memory has both versions): {t}')
                continue
            out = rec['zh']
        else:
            lines = body.split('\n')
            _, missed = place(lines, [(i, e, z) for i, z, e in rec['pairs']])
            if missed:
                print(f'{len(missed)} translated lines not found (edited after recording?): {t}')
                missed_total += len(missed)
            out = '\n'.join(lines)
        if t != f:
            os.remove(path(t))
        write(f, put_back(out, aside))
        files += 1
    print(f'restore: {files} files, {missed_total} translated lines not found')


def doc_glossary(recs):
    """Chinese line -> its most frequent English translation over all documents (for lines that moved between files)."""
    seen = collections.defaultdict(collections.Counter)
    for r in recs.values():
        if is_doc(r['f']):
            for _, z, e in r['pairs']:
                if ZH.search(z):
                    seen[z][e] += 1
    return {z: c.most_common(1)[0][0] for z, c in seen.items()}


def cmd_apply(args):
    recs = load()
    glossary = doc_glossary(recs)
    files = left_total = 0
    for rec in selected(recs, args):
        f, t = rec['f'], target(rec)
        if not exists(f):
            if not exists(t):
                print(f'gone (deleted upstream?): {f}')
            continue
        body, aside = set_aside(read(f))
        left = 0
        if rec.get('whole') == 'strip':
            out = strip_chinese_half(body)
        elif rec.get('whole') == 'text':
            if body == rec['en']:
                continue
            if body != rec['zh']:
                print(f'changed upstream, translate it by hand (the memory has the old translation): {f}')
                left_total += 1
                continue
            out = rec['en']
        else:
            lines = body.split('\n')
            done, missed = place(lines, rec['pairs'])
            spare = collections.defaultdict(collections.deque)  # lines that moved further than WINDOW
            for _, z, e in missed:
                spare[z].append(e)
            last = {z: e for _, z, e in rec['pairs']}
            keep, ruled, doc = set(rec['keep']), rule_keep(t, lines), is_doc(f)
            for k, ln in enumerate(lines):
                if done[k] or not ZH.search(ln):
                    continue
                if spare.get(ln):
                    lines[k] = spare[ln].popleft()
                elif digest(ln) in keep or k in ruled:
                    continue
                elif ln in last:  # a copy of a translated line
                    lines[k] = last[ln]
                elif doc and ln in glossary:  # a line that moved here from another document
                    lines[k] = glossary[ln]
                elif untranslated(ln, doc):
                    left += 1
            out = '\n'.join(lines)
        if t != f:
            os.remove(path(f))
        write(t, put_back(out, aside))
        files += 1
        if left:
            print(f'{left:5d} lines left to translate: {t}')
            left_total += left
    print(f'apply: {files} files written, {left_total} lines left to translate')


# ---- stats ---------------------------------------------------------------------------------------------------------

def listed_files():
    return sorted({f for f in git('ls-files').split('\n') + git('ls-files', '--others', '--exclude-standard').split('\n') if f})


def mostly_chinese(lines):
    text = [ln for ln in lines if ln.strip()]
    return sum(1 for ln in text if untranslated(ln, True)) >= 0.3 * max(1, len(text))


def cmd_accept(args):
    recs = load()
    by_target = {target(r): r for r in recs.values()}
    for p in args:
        rel = rel_of(p)
        body, _ = set_aside(read(rel))
        rec = by_target.get(rel) or recs.get(rel)
        if rec is None:
            rec = recs[rel] = {'f': rel, 'pairs': [], 'keep': []}
        if rec.get('whole'):
            print(f'recorded as a whole file, nothing to accept: {rel}')
            continue
        known = {e for _, _, e in rec['pairs']}
        new = {digest(ln) for ln in body.split('\n') if ZH.search(ln) and ln not in known} - set(rec['keep'])
        rec['keep'] = sorted(set(rec['keep']) | new)
        print(f'{len(new)} Chinese lines kept on purpose: {rel}')
    save(recs)


def cmd_stats(args):
    recs = load()
    by_target = {target(r): r for r in recs.values()}
    want = [rel_of(a).rstrip('/') for a in args]
    rows = []
    twins = []
    for rel in listed_files():
        if want and not any(rel == w or rel.startswith(w + '/') for w in want):
            continue
        if not exists(rel) or not rel.endswith(TEXT_EXTS) or rel.startswith(EXCLUDED) or rel.endswith('.en.md'):
            continue
        rec = by_target.get(rel) or recs.get(rel)
        if rec is None and (ignored(rel) or not in_scope(rel) and not is_doc(rel)):
            continue
        try:
            body, _ = set_aside(read(rel))
        except UnicodeDecodeError:
            continue
        if not ZH.search(body):
            continue
        lines = body.split('\n')
        if is_doc(rel) and (rel in TWINS or exists(rel[:-3] + '.en.md') and mostly_chinese(lines)):
            twins.append(rel)
            continue
        if rec and rec.get('whole'):
            if body != rec['en']:
                rows.append((1, 0, rel, 'whole file: differs from its recorded translation'))
            continue
        keep = set(rec['keep']) if rec else set()
        known = {e for _, _, e in rec['pairs']} if rec else set()
        ruled = rule_keep(rel, lines)
        fresh = [ln for k, ln in enumerate(lines)
                 if ZH.search(ln) and digest(ln) not in keep and ln not in known and k not in ruled]
        todo = sum(1 for ln in fresh if untranslated(ln, is_doc(rel)))
        note = 'recorded' if rec else 'new' if in_scope(rel) else 'new, outside DOC_PATTERNS: add a pattern or translate it by hand'
        if todo or (rec and fresh):
            rows.append((todo, len(fresh) - todo, rel, note))
    for todo, other, rel, note in rows:
        extra = f' (+{other} new Chinese lines that look like data: check them)' if other else ''
        print(f'{todo:6d}  {rel}  [{note}]{extra}')
    for rel in twins:
        print(f'TWIN (an English version exists; delete this Chinese one): {rel}')
    print(f'stats: {sum(r[0] for r in rows)} lines to translate in {len(rows)} files; {len(twins)} Chinese twins')


if __name__ == '__main__':
    cmds = {'record': cmd_record, 'restore': cmd_restore, 'apply': cmd_apply, 'stats': cmd_stats, 'accept': cmd_accept}
    if len(sys.argv) < 2 or sys.argv[1] not in cmds:
        print(__doc__)
        sys.exit(2)
    cmds[sys.argv[1]](sys.argv[2:])
