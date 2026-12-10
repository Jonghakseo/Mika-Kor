#!/usr/bin/env python3
"""Kotlin 밖의 코드 파일에서 주석만 바뀌었는지 본다.
사용: othercheck.py [--rev REV] [파일...]   (REV 기본값 HEAD. 파일이 없으면 REV와 다른 대상 파일 전부)
JS 비교에는 node와 typescript 모듈이 필요하다(NODE, NODE_PATH 환경변수로 지정할 수 있다). 없으면 그 비교만 건너뛴다.

파일 종류별 확인:
  .py            tokenize 로 주석과 독스트링을 뺀 토큰 열이 같은가 + py_compile
  .js            TypeScript 파서로 주석을 뺀 토큰 열이 같은가 + node --check
  .xml .html     <!-- --> 를 지운 글자가 같은가(html 의 script/style 안은 줄 단위 규칙) + xmllint(xml)
  .css           /* */ 를 지운 글자가 같은가
  그 밖(# 주석)   바뀐 줄마다 '#' 앞의 코드가 같은가. 아니면 사람이 볼 줄로 표시 + bash -n(sh)
공통: 줄 수가 같아야 한다.
"""
import io, os, re, shutil, subprocess, sys, tempfile, tokenize
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from common import CODE_EXTS, EXCLUDED, NOTICE, ROOT, ZH, git, show  # noqa: E402
NODE = os.environ.get('NODE') or shutil.which('node')
REV = 'HEAD'


def head(rel):
    return show(REV, rel) or ''


def py_tokens(src):
    toks = list(tokenize.generate_tokens(io.StringIO(src).readline))
    out = []
    prev_sig = None
    for i, t in enumerate(toks):
        if t.type in (tokenize.COMMENT, tokenize.NL):
            continue
        if t.type == tokenize.STRING and (prev_sig is None or prev_sig in (tokenize.NEWLINE, tokenize.INDENT, tokenize.DEDENT)):
            nxt = next((x for x in toks[i + 1:] if x.type not in (tokenize.COMMENT, tokenize.NL)), None)
            if nxt is not None and nxt.type == tokenize.NEWLINE:
                out.append((tokenize.STRING, '<docstring>'))
                prev_sig = t.type
                continue
        out.append((t.type, t.string))
        prev_sig = t.type
    return out


def js_tokens(text):
    with tempfile.NamedTemporaryFile('w', suffix='.js', encoding='utf-8', delete=False) as f:
        f.write(text)
    try:
        r = subprocess.run([NODE, os.path.join(HERE, 'jstokens.js'), f.name], capture_output=True, text=True)
    finally:
        os.remove(f.name)
    if r.returncode:
        return None, r.stderr.strip()[-300:]
    return r.stdout, r.stderr.strip()


def hash_rule(old_lines, new_lines):
    """-> (ok, flagged lines). A changed line is fine when everything before its comment marker is unchanged."""
    flagged = []
    for n, (o, w) in enumerate(zip(old_lines, new_lines), 1):
        if o == w:
            continue
        so, sw = o.lstrip(), w.lstrip()
        if so.startswith('#') and sw.startswith('#') and o[:len(o) - len(so)] == w[:len(w) - len(sw)]:
            continue
        m = re.search(r'\s#', o)
        if m and w[:m.end()] == o[:m.end()]:
            continue
        flagged.append(n)
    return flagged


def check(rel):
    msgs = []
    old, new = head(rel), open(os.path.join(ROOT, rel), encoding='utf-8').read()
    if NOTICE not in old and NOTICE in new:
        new = '\n'.join(l for l in new.split('\n') if NOTICE not in l)
    if old == new:
        return ['unchanged']
    if old.count('\n') != new.count('\n'):
        msgs.append(f'line count changed: {old.count(chr(10))} -> {new.count(chr(10))}')
    ext = os.path.splitext(rel)[1]
    ol, nl = old.split('\n'), new.split('\n')
    if ext == '.py':
        try:
            if py_tokens(old) != py_tokens(new):
                msgs.append('CODE CHANGED (python tokens differ outside comments and docstrings)')
        except Exception as e:  # noqa: BLE001
            msgs.append(f'tokenize failed: {e}')
        r = subprocess.run([sys.executable, '-m', 'py_compile', os.path.join(ROOT, rel)], capture_output=True, text=True)
        if r.returncode:
            msgs.append('py_compile failed: ' + r.stderr.strip()[-200:])
    elif ext == '.js' and not NODE:
        msgs.append('node not found (set NODE): the JS tokens were not compared')
    elif ext == '.js':
        a, ea = js_tokens(old)
        b, eb = js_tokens(new)
        if a is None or b is None:
            msgs.append('JS tokens not compared (is the typescript module installed? set NODE_PATH): ' + (ea if a is None else eb))
        elif a != b:
            msgs.append('CODE CHANGED (js tokens differ outside comments)')
        elif ea != eb:
            msgs.append(f'parse diagnostics differ: {ea} -> {eb}')
        r = subprocess.run([NODE, '--check', os.path.join(ROOT, rel)], capture_output=True, text=True)
        if r.returncode:
            msgs.append('node --check failed: ' + r.stderr.strip()[-200:])
    elif ext in ('.xml', '.html'):
        blank = lambda s: re.sub(r'<!--.*?-->', lambda m: '<!--' + '\n' * m.group(0).count('\n') + '-->', s, flags=re.S)
        if blank(old) != blank(new):
            lines = [n for n, (o, w) in enumerate(zip(blank(old).split('\n'), blank(new).split('\n')), 1) if o != w]
            msgs.append(f'changed outside <!-- --> comments at lines {lines[:12]} (script/style comments or text: review by hand)')
        if ext == '.xml':
            r = subprocess.run(['xmllint', '--noout', os.path.join(ROOT, rel)], capture_output=True, text=True)
            if r.returncode:
                msgs.append('xmllint failed: ' + r.stderr.strip()[-200:])
    elif ext == '.css':
        blank = lambda s: re.sub(r'/\*.*?\*/', lambda m: '/*' + '\n' * m.group(0).count('\n') + '*/', s, flags=re.S)
        if blank(old) != blank(new):
            msgs.append('changed outside /* */ comments')
    else:
        fl = hash_rule(ol, nl)
        if fl:
            msgs.append(f'lines changed outside # comments (review by hand): {fl[:30]}')
        if ext == '.sh':
            r = subprocess.run(['bash', '-n', os.path.join(ROOT, rel)], capture_output=True, text=True)
            if r.returncode:
                msgs.append('bash -n failed: ' + r.stderr.strip()[-200:])
    left = sum(len(ZH.findall(l)) for l in nl)
    return msgs + [f'chinese-left={left}']


if __name__ == '__main__':
    files = sys.argv[1:]
    if files[:1] == ['--rev']:
        REV, files = files[1], files[2:]
    if not files:
        files = [f for f in git('diff', '--name-only', '--diff-filter=M', REV).split('\n')
                 if f and not f.endswith(CODE_EXTS + ('.md', '.json')) and not f.startswith(EXCLUDED)]
    bad = 0
    for rel in files:
        msgs = check(rel)
        problems = [m for m in msgs if not m.startswith('chinese-left') and m != 'unchanged']
        bad += bool(problems)
        print(('!! ' if problems else 'ok ') + rel + ' :: ' + ' | '.join(msgs))
    print(f'{len(files)} files, {bad} need attention')
