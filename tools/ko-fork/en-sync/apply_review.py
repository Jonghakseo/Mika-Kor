#!/usr/bin/env python3
"""검수 결과(briefs/review-*.md 형식)를 번역 결과물에 반영한다.
사용: apply_review.py docs|cmt <작업 폴더> <검수 결과 .jsonl> [--dry-run]
작업 폴더는 doc.py split 이나 cmt.py extract 를 한 폴더다. --dry-run 은 고치지 않고 검사만 한다."""
import json, os, sys
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import cmt, doc
kind, work, path = sys.argv[1], os.path.abspath(sys.argv[2]), sys.argv[3]
name = os.path.basename(path)
dry = '--dry-run' in sys.argv
rows, bad = cmt.read_batch(path)
msgs = list(bad)
CLASSES = {'meaning', 'omission', 'addition', 'terminology', 'readability'}
applied = 0
if kind == 'docs':
    by = {}
    for r in rows:
        if not isinstance(r, dict) or not {'chunk', 'line', 'class', 'fixed'} <= set(r) or r['class'] not in CLASSES or not isinstance(r['fixed'], str):
            msgs.append(f'invalid object: {json.dumps(r, ensure_ascii=False)[:120]}')
            continue
        by.setdefault(r['chunk'][:-3] if r['chunk'].endswith('.md') else r['chunk'], []).append(r)
    manifest = doc.load_manifest(work)
    for cid, items in by.items():
        sp, op = os.path.join(work, 'src', cid + '.md'), os.path.join(work, 'out', cid + '.md')
        keep = doc.keep_of(manifest, cid)
        if not os.path.exists(op):
            msgs.append(f'{cid}: no such chunk')
            continue
        src, out = doc.read_lines(sp), doc.read_lines(op)
        new = list(out)
        for r in items:
            n = r['line']
            if not isinstance(n, int) or not 1 <= n <= len(out):
                msgs.append(f'{cid}: line {n} is out of range (1..{len(out)})')
                continue
            if '\n' in r['fixed']:
                msgs.append(f'{cid} line {n}: "fixed" must be a single line')
                continue
            new[n - 1] = r['fixed']
            applied += 1
        problems = doc.check_lines(src, new, keep)
        before = set(doc.check_lines(src, out, keep))
        fresh = [p for p in problems if p not in before]
        msgs += [f'{cid}: {p}' for p in fresh]
        if not dry and not fresh:
            open(op, 'w', encoding='utf-8', newline='\n').write('\n'.join(new) + '\n')
else:
    by = {}
    for r in rows:
        if not isinstance(r, dict) or not {'batch', 'id', 'class', 'fixed'} <= set(r) or r['class'] not in CLASSES:
            msgs.append(f'invalid object: {json.dumps(r, ensure_ascii=False)[:120]}')
            continue
        by.setdefault(r['batch'], []).append(r)
    for batch, items in by.items():
        ip, op = os.path.join(work, 'in', batch), os.path.join(work, 'out', batch)
        if not os.path.exists(op):
            msgs.append(f'{batch}: no such batch')
            continue
        src = {r['id']: r for r in cmt.read_batch(ip)[0]}
        out_rows = cmt.read_batch(op)[0]
        pos = {r['id']: i for i, r in enumerate(out_rows)}
        ok = True
        for r in items:
            s = src.get(r['id'])
            if s is None or r['id'] not in pos:
                msgs.append(f'{batch}: id {r["id"]} is not in this batch')
                ok = False
                continue
            norm = cmt.normalize(s['zh'], r['fixed'])
            if norm is None:
                msgs.append(f'{batch} id {r["id"]}: "fixed" must be a list of exactly {len(s["zh"])} strings')
                ok = False
                continue
            ps = cmt.problems(s['k'], s['zh'], norm)
            if ps:
                msgs += [f'{batch} id {r["id"]}: {p}' for p in ps]
                ok = False
                continue
            out_rows[pos[r['id']]] = {'id': r['id'], 'en': norm}
            applied += 1
        if not dry and ok:
            open(op, 'w', encoding='utf-8', newline='\n').write('\n'.join(json.dumps(x, ensure_ascii=False) for x in out_rows) + '\n')
for m in msgs[:60]:
    print(m)
print(f'{name}: {len(rows)} findings, {applied} applicable' + ('' if msgs else ' -- OK') + (' (dry run)' if dry else ''))
sys.exit(1 if msgs else 0)
