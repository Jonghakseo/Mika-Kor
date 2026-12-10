#!/usr/bin/env python3
"""Translate the Chinese comments of Kotlin / Java / AIDL / C sources to English without touching code, and keep that
translation in step with the upstream repository.

A comment is cut into "units" (one block comment, or a run of consecutive full-line // comments, or one trailing
// comment). Each unit is a list of lines; a line is (prefix, body, suffix) where prefix and suffix are comment
syntax and whitespace that never change. Only the bodies of lines that contain Chinese are replaced, so the
number of lines and every byte of code stay the same. The fork's notice line is set aside before a file is cut
into units and put back afterwards.

memory/comments.jsonl maps the Chinese bodies of a unit to its English bodies. Restoring looks an English unit up the
other way round; memory/comment-ambiguous.jsonl lists, per file, the English units that cannot be looked up that
way (more than one Chinese unit became the same English, or the file holds a different translation than the memory).
memory/comment-alternates.jsonl keeps earlier English versions of a unit whose translation was changed later, so that
files that still have them can be restored too.

Commands (run from anywhere inside the repository):
  extract <dir> [--han N] [paths]   write <dir>/units.jsonl and <dir>/in/batch-NNNN.jsonl (units without a translation)
  check <dir> <batch>               validate <dir>/out/batch-NNNN.jsonl against <dir>/in/batch-NNNN.jsonl
  status <dir> [-v]                 which batches are done, missing or failing
  merge <dir>                       fold every valid <dir>/out/batch-*.jsonl into the memory
  apply [paths]                     replace Chinese comment bodies with their translation from the memory
  restore [paths]                   English -> Chinese (before merging the upstream repository)
  record <rev> [paths]              learn from <rev> (Chinese) and the working tree (English): update the memory and the
                                    ambiguous list. Run it after the translated files are final.
  verify <rev> [paths]              prove that the working tree differs from <rev> only inside comments
  stats [paths]                     Chinese comments that have no translation yet
  xout [paths]                      replace every Chinese character in comments with X (a dry run that proves the lexer)
"""
import collections
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from common import (CODE_EXTS, HAN, HANGUL, MEMORY_DIR, ROOT, ZH, git, put_back, read,  # noqa: E402
                    read_jsonl, rel_of, set_aside, show, write, write_jsonl)
from ktlex import lang_of, strip_comments, tokens  # noqa: E402

MEMORY = os.environ.get('CMT_MEMORY', os.path.join(MEMORY_DIR, 'comments.jsonl'))
AMBIGUOUS = os.path.join(MEMORY_DIR, 'comment-ambiguous.jsonl')
# earlier English versions of a unit whose translation was changed later: files that still have them can be restored
ALTERNATES = os.path.join(MEMORY_DIR, 'comment-alternates.jsonl')
EXTS = CODE_EXTS

LINE_PREFIX = re.compile(r'//[/!]*[ \t]*')
BLOCK_FIRST = re.compile(r'/\*+!?[ \t]*')
BLOCK_MID = re.compile(r'[ \t]*(?:\*(?!/)[ \t]*)?')
BLOCK_END = re.compile(r'[ \t]*\*+/$')


def needs(body):
    """A line to translate: it has Chinese characters or full-width punctuation, and no Korean (the fork's own notes)."""
    return bool(ZH.search(body)) and not HANGUL.search(body)


def tracked(paths):
    files = []
    if paths:
        for p in paths:
            if os.path.isdir(p):
                files += git('ls-files', rel_of(p)).split('\n')
            else:
                files.append(rel_of(p))
    else:
        files = git('ls-files').split('\n')
    return sorted(f for f in files if f.endswith(EXTS) and os.path.exists(os.path.join(ROOT, f)))


def units_of(text, lang):
    """Comment units in file order: {'kind', 'spans': [(start, end)], 'lines': [(prefix, body, suffix)], 'ctx': [...]}."""
    toks = tokens(text, lang)
    res = []

    def line_start(pos):
        return text.rfind('\n', 0, pos) + 1

    def line_end(pos):
        j = text.find('\n', pos)
        return len(text) if j < 0 else j

    def full_line(a):
        return text[line_start(a):a].strip() == ''

    def after(end, count=2):
        got = []
        pos = line_end(end)
        while len(got) < count and pos < len(text):
            nxt = line_end(pos + 1)
            ln = text[pos + 1:nxt].strip()
            if ln:
                got.append(ln[:140])
            pos = nxt
        return got

    i = 0
    while i < len(toks):
        kind, a, b = toks[i]
        if kind == 'block':
            parts = []
            lines = text[a:b].split('\n')
            for k, ln in enumerate(lines):
                pre = (BLOCK_FIRST if k == 0 else BLOCK_MID).match(ln).group(0)
                rest = ln[len(pre):]
                suf = ''
                if k == len(lines) - 1:
                    e = BLOCK_END.search(rest)
                    if e:
                        suf = rest[e.start():]
                        rest = rest[:e.start()]
                body = rest.rstrip()
                parts.append((pre, body, rest[len(body):] + suf))
            inline = not full_line(a) or text[b:line_end(b)].strip() != ''
            ctx = [text[line_start(a):line_end(b)].strip()[:200]] if inline and len(lines) == 1 else after(b)
            res.append({'kind': 'block', 'spans': [(a, b)], 'lines': parts, 'ctx': ctx})
            i += 1
        elif kind == 'line':
            spans = [(a, b)]
            trailing = not full_line(a)
            j = i + 1
            if not trailing:
                while j + 1 < len(toks) and toks[j][0] == 'code' and toks[j + 1][0] == 'line':
                    gap = text[toks[j][1]:toks[j][2]]
                    if gap.count('\n') == 1 and gap.strip() == '':
                        spans.append((toks[j + 1][1], toks[j + 1][2]))
                        j += 2
                    else:
                        break
            parts = []
            for sa, sb in spans:
                t = text[sa:sb]
                pre = LINE_PREFIX.match(t).group(0)
                rest = t[len(pre):]
                body = rest.rstrip()
                parts.append((pre, body, rest[len(body):]))
            ctx = [text[line_start(a):a].strip()[:200]] if trailing else after(spans[-1][1])
            res.append({'kind': 'line', 'spans': spans, 'lines': parts, 'ctx': ctx})
            i = j
        else:
            i += 1
    for u in res:  # the split must be lossless
        if u['kind'] == 'block':
            assert '\n'.join(p + b + s for p, b, s in u['lines']) == text[u['spans'][0][0]:u['spans'][0][1]]
        else:
            for (sa, sb), (p, b, s) in zip(u['spans'], u['lines']):
                assert p + b + s == text[sa:sb]
    return res


def bodies_of(unit):
    return [b for _, b, _ in unit['lines']]


def key_of(bodies):
    return '\n'.join(bodies)


def render(unit, bodies, only_chinese=True):
    """Edits that give this unit new line bodies. With only_chinese, lines that need no translation keep their body."""
    new_lines = [(p, (nb if needs(b) or not only_chinese else b), s) for (p, b, s), nb in zip(unit['lines'], bodies)]
    if unit['kind'] == 'block':
        a, b = unit['spans'][0]
        return [(a, b, '\n'.join(p + x + s for p, x, s in new_lines))]
    return [(sa, sb, p + x + s) for (sa, sb), (p, x, s) in zip(unit['spans'], new_lines)]


def splice(text, edits):
    for a, b, rep in sorted(edits, reverse=True):
        text = text[:a] + rep + text[b:]
    return text


def load_memory():
    return {key_of(r['zh']): r['en'] for r in read_jsonl(MEMORY)}


def save_memory(mem):
    write_jsonl(MEMORY, [{'zh': k.split('\n'), 'en': mem[k]} for k in sorted(mem)])


def load_alternates():
    return [(key_of(r['zh']), r['en']) for r in read_jsonl(ALTERNATES)]


def reverse(mem):
    """English key -> set of Chinese keys (the current translations and the earlier ones)."""
    back = collections.defaultdict(set)
    for k, en in list(mem.items()) + load_alternates():
        back[key_of(en)].add(k)
    return back


def load_ambiguous():
    return {r['f']: r['u'] for r in read_jsonl(AMBIGUOUS)}


def save_ambiguous(amb):
    write_jsonl(AMBIGUOUS, [{'f': f, 'u': amb[f]} for f in sorted(amb)])


# ---- checks on one translated unit -------------------------------------------------------------------------------

QUOTED = re.compile(r'`[^`\n]*`|"[^"\n]*"|“[^”\n]*”')
CODE_SPAN = re.compile(r'`[^`\n]+`')
KDOC_REF = re.compile(r'\[[A-Za-z_][\w.]*(?:\([^\]\n]*\))?\]')
KDOC_TAG = re.compile(r'@(?:param|property|throws|exception|see|sample|receiver|constructor|return|author|since|suppress)\b(?:[ \t]+[\w.\[\]]+)?')
URL = re.compile(r'https?://[^\s)>\]`"\'，。；、）】」]*[^\s)>\]`"\'，。；、）】」.,;:!?]')
ISSUE = re.compile(r'(?<![\w&])#\d+\b')
# RepoRulesTest.adaptedFilesAreListedInNotices treats these phrases near the top of a file as third-party attribution
ORIGIN_EN = re.compile(r'(?i)(copyright(?!.*mika authors)|(adapted|ported|derived|copied) from|\bportions\b)')
ORIGIN_ZH = re.compile(r'(?i)(仿照|移植自|(?<!来)源自|版权|著作权|copyright|(adapted|ported|derived|copied) from|\bportions\b)')
# RepoRulesTest.vendorNamesOnlyInDeviceProfile rejects a phone vendor name right after a double quote in Kotlin
VENDOR = re.compile(r'"(?i:xiaomi|redmi|poco|oppo|oneplus|realme|vivo|iqoo|honor|huawei|samsung|nubia|redmagic|meizu|zte|motorola|lenovo|asus|tecno|infinix|transsion|hyperos|miui|coloros|oxygenos|magicos|originos|funtouch|harmonyos|emui|one ?ui|flyme)"')


def normalize(zh, en):
    """Fix what can be fixed mechanically; returns the list to store, or None when the shape is wrong."""
    if not isinstance(en, list) or len(en) != len(zh) or not all(isinstance(x, str) for x in en):
        return None
    return [(e.strip() if needs(z) else z) for z, e in zip(zh, en)]


def problems(kind, zh, en):
    """Why this translation cannot be applied (empty list = fine). `en` is already normalized."""
    out = []
    # a code span may run over two lines: text that is inside backticks when the unit is read as a whole is not "left over"
    whole_bare = re.sub(r'`[^`]*`', '', '\n'.join(QUOTED.sub('', e) for e in en))
    for i, (z, e) in enumerate(zip(zh, en)):
        if not needs(z):
            continue
        if not e:
            out.append(f'line {i + 1}: empty translation')
            continue
        if '\n' in e or '\r' in e:
            out.append(f'line {i + 1}: contains a line break')
        if kind == 'block' and (e.count('*/') != z.count('*/') or e.count('/*') != z.count('/*')):
            out.append(f'line {i + 1}: a block comment line must keep exactly the */ and /* sequences of the Chinese line (none, unless the Chinese has them)')
        bare = QUOTED.sub('', e)
        left = [ch for ch in ZH.findall(bare) if ch in whole_bare]
        if left:
            out.append(f'line {i + 1}: Chinese text or full-width punctuation left outside quotes/backticks: {"".join(left)[:30]}')
        if VENDOR.search(e):
            out.append(f'line {i + 1}: a phone vendor name alone in double quotes (write it without quotes)')
        han = len(HAN.findall(z))
        if han >= 10 and len(e) < han:
            out.append(f'line {i + 1}: translation looks truncated ({han} Chinese characters became {len(e)} characters)')
    zh_all, en_all = '\n'.join(zh), '\n'.join(en)
    if ORIGIN_EN.search(en_all) and not ORIGIN_ZH.search(zh_all):
        out.append(f'the phrase "{ORIGIN_EN.search(en_all).group(0)}" marks third-party code in this repository; the Chinese does not say '
                   f'that, so rephrase (for example: based on, taken from, computed from, built from, comes from, parts)')
    if re.search('仿照|移植自|(?<!来)源自', zh_all) and not ORIGIN_EN.search(en_all):
        out.append('the Chinese names the origin of borrowed code (仿照 / 移植自 / 源自): use "adapted from" / "ported from" / "derived from"')
    for name, rx in (('code span', CODE_SPAN), ('KDoc reference', KDOC_REF), ('KDoc tag', KDOC_TAG), ('URL', URL), ('issue number', ISSUE)):
        want = collections.Counter(m for m in rx.findall(zh_all) if not ZH.search(m))
        have = collections.Counter(rx.findall(en_all))
        for tok, cnt in want.items():
            if have[tok] < cnt:
                out.append(f'lost {name}: {tok}')
    return out


# ---- translation batches -----------------------------------------------------------------------------------------

def cmd_extract(args):
    out_dir = os.path.abspath(args[0])
    budget = int(args[args.index('--han') + 1]) if '--han' in args else 6000
    rest = args[1:]
    if '--han' in rest:
        i = rest.index('--han')
        rest = rest[:i] + rest[i + 2:]
    os.makedirs(os.path.join(out_dir, 'in'), exist_ok=True)
    os.makedirs(os.path.join(out_dir, 'out'), exist_ok=True)
    mem = load_memory()
    done_en = set(reverse(mem))
    seen = set(mem)
    batches, cur, cur_han = [], [], 0
    uid = 0
    total_units = total_han = files_hit = 0
    with open(os.path.join(out_dir, 'units.jsonl'), 'w', encoding='utf-8', newline='\n') as allf:
        for rel in tracked(rest):
            text, _ = set_aside(read(rel))
            if not ZH.search(text):
                continue
            hit = False
            for n, u in enumerate(units_of(text, lang_of(rel))):
                bodies = bodies_of(u)
                if not any(needs(b) for b in bodies):
                    continue
                k = key_of(bodies)
                if k in done_en and k not in seen:  # already English (Chinese left only inside quotes)
                    continue
                hit = True
                han = sum(len(HAN.findall(b)) for b in bodies if needs(b))
                total_units += 1
                total_han += han
                allf.write(json.dumps({'f': rel, 'n': n, 'kind': u['kind'], 'zh': bodies}, ensure_ascii=False) + '\n')
                if k in seen:
                    continue
                seen.add(k)
                uid += 1
                short = rel.replace('src/main/java/com/wangzan101/mika/', '').replace('src/main/kotlin/com/wangzan101/mika/', '') \
                    .replace('src/test/java/com/wangzan101/mika/', 'test/').replace('src/test/kotlin/com/wangzan101/mika/', 'test/') \
                    .replace('src/androidTest/java/com/wangzan101/mika/', 'androidTest/')
                rec = {'id': uid, 'f': short, 'k': u['kind'], 'ctx': u['ctx'], 'zh': bodies}
                if cur and (cur_han + han > budget or len(cur) >= 220):
                    batches.append(cur)
                    cur, cur_han = [], 0
                cur.append(rec)
                cur_han += han
            files_hit += hit
    if cur:
        batches.append(cur)
    for i, b in enumerate(batches, 1):
        write_jsonl(os.path.join(out_dir, 'in', f'batch-{i:04d}.jsonl'), b)
    new_han = sum(len(HAN.findall(b)) for batch in batches for rec in batch for b in rec['zh'] if needs(b))
    print(f'files with Chinese comments: {files_hit}; units: {total_units}; Chinese characters: {total_han}')
    print(f'to translate (not in memory, deduplicated): {uid} units, {new_han} Chinese characters, {len(batches)} batches')


def read_batch(file):
    rows, bad = [], []
    with open(file, encoding='utf-8') as f:
        for n, ln in enumerate(f, 1):
            if not ln.strip():
                continue
            try:
                rows.append(json.loads(ln))
            except Exception as e:  # noqa: BLE001
                bad.append(f'line {n}: not valid JSON ({e})')
    return rows, bad


def check_batch(out_dir, name):
    """-> (good {key: en}, messages). A unit with any problem is not accepted."""
    src, _ = read_batch(os.path.join(out_dir, 'in', name))
    out_path = os.path.join(out_dir, 'out', name)
    if not os.path.exists(out_path):
        return {}, [f'{name}: output file is missing: {out_path}']
    rows, msgs = read_batch(out_path)
    got = {}
    for r in rows:
        if isinstance(r, dict) and 'id' in r:
            got[r['id']] = r.get('en')
    good = {}
    for rec in src:
        en = got.get(rec['id'])
        if en is None:
            msgs.append(f'id {rec["id"]}: missing')
            continue
        norm = normalize(rec['zh'], en)
        if norm is None:
            msgs.append(f'id {rec["id"]}: "en" must be a list of exactly {len(rec["zh"])} strings (one per source line)')
            continue
        ps = problems(rec['k'], rec['zh'], norm)
        if ps:
            msgs += [f'id {rec["id"]}: {p}' for p in ps]
        else:
            good[key_of(rec['zh'])] = norm
    return good, msgs


def cmd_check(args):
    out_dir = os.path.abspath(args[0])
    name = args[1] if args[1].endswith('.jsonl') else f'batch-{int(args[1]):04d}.jsonl'
    good, msgs = check_batch(out_dir, name)
    for m in msgs[:80]:
        print(m)
    if len(msgs) > 80:
        print(f'... and {len(msgs) - 80} more')
    src, _ = read_batch(os.path.join(out_dir, 'in', name))
    print(f'{name}: {len(good)} of {len(src)} units accepted' + ('' if msgs else ' -- OK'))
    sys.exit(1 if msgs else 0)


def cmd_status(args):
    out_dir = os.path.abspath(args[0])
    ok = failing = missing = 0
    for name in sorted(os.listdir(os.path.join(out_dir, 'in'))):
        if not os.path.exists(os.path.join(out_dir, 'out', name)):
            missing += 1
            if '-v' in args:
                print('MISSING', name)
            continue
        good, msgs = check_batch(out_dir, name)
        if msgs:
            failing += 1
            print('FAILING', name, len(msgs))
        else:
            ok += 1
    print(f'batches: {ok} ok, {failing} failing, {missing} missing')


def cmd_merge(args):
    out_dir = os.path.abspath(args[0])
    mem = load_memory()
    before = len(mem)
    bad = 0
    for name in sorted(os.listdir(os.path.join(out_dir, 'in'))):
        good, msgs = check_batch(out_dir, name)
        mem.update(good)
        bad += len(msgs)
    save_memory(mem)
    print(f'memory: {before} -> {len(mem)} entries; unresolved messages: {bad}')


# ---- source files --------------------------------------------------------------------------------------------------

def transform(paths, fn, label, done=None):
    """Run fn(rel, unit, bodies, stats) -> edits or None over every unit, then done(rel, stats) once per file; write a
    file only when its code stays the same."""
    changed = skipped = 0
    stats = collections.Counter()
    for rel in tracked(paths):
        text, aside = set_aside(read(rel))
        lang = lang_of(rel)
        edits = []
        for u in units_of(text, lang):
            new = fn(rel, u, bodies_of(u), stats)
            if new is not None:
                edits += new
        if done:
            done(rel, stats)
        if not edits:
            continue
        out = splice(text, edits)
        if out == text:
            continue
        if strip_comments(out, lang) != strip_comments(text, lang) or out.count('\n') != text.count('\n'):
            skipped += 1
            print(f'SKIPPED (code would change): {rel}')
            continue
        write(rel, put_back(out, aside))
        changed += 1
    extra = ''.join(f', {v} {k}' for k, v in sorted(stats.items()))
    print(f'{label}: {changed} files changed, {skipped} skipped{extra}')
    return stats


def cmd_apply(args):
    mem = load_memory()
    done_en = set(reverse(mem))

    def fn(rel, u, bodies, stats):
        if not any(needs(b) for b in bodies):
            return None
        en = mem.get(key_of(bodies))
        if en is None:
            if key_of(bodies) not in done_en:
                stats['units without a translation'] += 1
            return None
        return render(u, en)
    transform(args, fn, 'apply')


def restorer():
    """fn(rel, unit, bodies, stats) for transform(): the edits that turn an English unit the memory knows back into
    Chinese. A file's recorded choices (the ambiguous list) are used in file order; done(rel, stats) checks that all
    were used."""
    back = reverse(load_memory())
    amb = load_ambiguous()
    used = collections.Counter()

    def fn(rel, u, bodies, stats):
        exc = amb.get(rel, [])
        for j in range(used[rel], len(exc)):
            if exc[j][0] == bodies:
                used[rel] = j + 1
                return render(u, exc[j][1], only_chinese=False)
        zs = back.get(key_of(bodies))
        if not zs:
            return None
        if len(zs) > 1:
            stats['ambiguous units left in English'] += 1
            return None
        return render(u, next(iter(zs)).split('\n'), only_chinese=False)

    def done(rel, stats):
        if used[rel] < len(amb.get(rel, [])):
            stats['recorded ambiguous units not found'] += len(amb[rel]) - used[rel]
    return fn, done


def restored_text(rel, text, fn):
    """[text] (a version of [rel]) with the units the memory knows turned back into Chinese."""
    body, aside = set_aside(text)
    edits = []
    stats = collections.Counter()
    for u in units_of(body, lang_of(rel)):
        new = fn(rel, u, bodies_of(u), stats)
        if new is not None:
            edits += new
    return put_back(splice(body, edits), aside)


def cmd_restore(args):
    fn, done = restorer()
    transform(args, fn, 'restore', done)


def changed_files(rev, paths):
    names = git('diff', '--name-only', '--no-renames', rev, '--', *(paths or ['.'])).split('\n')
    return [n for n in names if n.endswith(EXTS) and os.path.exists(os.path.join(ROOT, n))]


def cmd_record(args):
    rev, paths = args[0], args[1:]
    mem = load_memory()
    # <rev> may already hold translations made before (a file translated in two rounds): turn those back first, so
    # that every translated unit of a file is observed and its ambiguous list is complete
    fn, _ = restorer()
    observed = {}
    unpaired = 0
    for rel in changed_files(rev, paths):
        old = show(rev, rel)
        if old is None:
            continue
        lang = lang_of(rel)
        zh_text, _ = set_aside(restored_text(rel, old, fn))
        en_text, _ = set_aside(read(rel))
        uz, ue = units_of(zh_text, lang), units_of(en_text, lang)
        if strip_comments(zh_text, lang) != strip_comments(en_text, lang) or len(uz) != len(ue) or any(
                a['kind'] != b['kind'] or len(a['lines']) != len(b['lines']) for a, b in zip(uz, ue)):
            print(f'CANNOT PAIR (code or comment layout differs from {rev}): {rel}')
            unpaired += 1
            continue
        observed[rel] = [(bodies_of(a), bodies_of(b)) for a, b in zip(uz, ue)
                         if bodies_of(a) != bodies_of(b) and any(needs(x) for x in bodies_of(a))]
    updated = 0
    alternates = load_alternates()
    for pairs in observed.values():
        for zh, en in pairs:
            old_en = mem.get(key_of(zh))
            if old_en != en:
                if old_en is not None and (key_of(zh), old_en) not in alternates:
                    alternates.append((key_of(zh), old_en))
                mem[key_of(zh)] = en
                updated += 1
    save_memory(mem)
    if alternates:
        write_jsonl(ALTERNATES, [{'zh': k.split('\n'), 'en': en} for k, en in sorted(alternates)])
    back = reverse(mem)
    amb = {f: v for f, v in load_ambiguous().items() if os.path.exists(os.path.join(ROOT, f)) and f not in observed}
    for rel, pairs in observed.items():
        # the units restore cannot find by looking the English up in the memory
        hard = [[en, zh] for zh, en in pairs if back[key_of(en)] != {key_of(zh)}]
        if hard:
            amb[rel] = hard
    save_ambiguous(amb)
    units = sum(len(p) for p in observed.values())
    print(f'record: {len(observed)} files, {units} translated units; memory {len(mem)} entries ({updated} added or changed); '
          f'{sum(len(v) for v in amb.values())} ambiguous units in {len(amb)} files; {unpaired} files not paired')


def cmd_xout(args):
    def fn(rel, u, bodies, stats):
        if not any(needs(b) for b in bodies):
            return None
        return render(u, [ZH.sub('X', b) if needs(b) else b for b in bodies])
    transform(args, fn, 'xout')


def cmd_verify(args):
    rev = args[0]
    paths = args[1:]
    bad = checked = 0
    for rel in changed_files(rev, paths):
        old = show(rev, rel)
        if old is None:
            continue
        lang = lang_of(rel)
        checked += 1
        if strip_comments(set_aside(old)[0], lang) != strip_comments(set_aside(read(rel))[0], lang):
            bad += 1
            print(f'CODE DIFFERS: {rel}')
    print(f'verify: {checked} changed source files compared with {rev}; {bad} differ outside comments')
    sys.exit(1 if bad else 0)


def cmd_stats(args):
    mem = load_memory()
    done_en = set(reverse(mem))
    files = units = known = han = 0
    rows = []
    for rel in tracked(args):
        text, _ = set_aside(read(rel))
        if not ZH.search(text):
            continue
        h = 0
        for u in units_of(text, lang_of(rel)):
            bodies = bodies_of(u)
            k = key_of(bodies)
            if any(needs(b) for b in bodies) and k not in done_en:
                units += 1
                known += k in mem
                h += sum(len(HAN.findall(b)) for b in bodies if needs(b))
        if h:
            files += 1
            han += h
            rows.append((h, rel))
    print(f'Chinese comments: {files} files, {units} units ({known} in the memory, {units - known} without a translation), '
          f'{han} characters')
    for h, rel in sorted(rows, reverse=True)[:15]:
        print(f'  {h:6d}  {rel}')


if __name__ == '__main__':
    cmds = {'extract': cmd_extract, 'check': cmd_check, 'status': cmd_status, 'merge': cmd_merge, 'apply': cmd_apply,
            'restore': cmd_restore, 'record': cmd_record, 'verify': cmd_verify, 'stats': cmd_stats, 'xout': cmd_xout}
    if len(sys.argv) < 2 or sys.argv[1] not in cmds:
        print(__doc__)
        sys.exit(2)
    cmds[sys.argv[1]](sys.argv[2:])
