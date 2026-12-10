#!/usr/bin/env python3
"""추적되는 md 파일의 상대 링크가 가리키는 파일이 있는지 본다. 사용: linkcheck.py [기준 파일로 저장할 경로]"""
import os, re, subprocess, sys, urllib.parse
ROOT = subprocess.run(['git', 'rev-parse', '--show-toplevel'], capture_output=True, text=True, cwd=os.path.dirname(os.path.abspath(__file__))).stdout.strip()
files = [f for f in subprocess.run(['git', 'ls-files', '*.md'], capture_output=True, text=True, cwd=ROOT).stdout.split('\n') if f and os.path.exists(os.path.join(ROOT, f))]
LINK = re.compile(r'\]\(\s*<?([^)\s>]+)>?(?:\s+"[^"]*")?\s*\)')
bad = []
for f in files:
    text = open(os.path.join(ROOT, f), encoding='utf-8').read()
    fenced = False
    for n, ln in enumerate(text.split('\n'), 1):
        if re.match(r'^\s*(```|~~~)', ln):
            fenced = not fenced
            continue
        if fenced:
            continue
        for t in LINK.findall(re.sub(r'`[^`\n]*`', '', ln)):
            if re.match(r'^[a-zA-Z][a-zA-Z0-9+.-]*:', t) or t.startswith('#'):
                continue
            path = urllib.parse.unquote(t.split('#')[0].split('?')[0])
            if not path:
                continue
            target = os.path.normpath(os.path.join(ROOT, path.lstrip('/')) if path.startswith('/') else os.path.join(ROOT, os.path.dirname(f), path))
            if not os.path.exists(target):
                bad.append(f'{f}:{n}: {t}')
out = '\n'.join(sorted(bad))
if len(sys.argv) > 1:
    open(sys.argv[1], 'w', encoding='utf-8').write(out + '\n')
print(out[:3000])
print(f'{len(files)} md files, {len(bad)} broken relative links')
