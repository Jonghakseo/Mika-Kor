#!/usr/bin/env python3
"""수정한 원본 파일에 포크의 수정 표시를 넣는다(이미 있으면 그대로). Apache-2.0 4(b)가 요구하는 표시다.
사용: addnotice.py <파일>...   또는   addnotice.py --changed   (HEAD와 다른 파일 전부. 포크가 새로 만든 파일은 뺀다)"""
import os, subprocess, sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import FORK_OWN, NOTICE as MSG, ROOT  # noqa: E402
HASH = ('.yml', '.yaml', '.sh', '.py', '.properties', '.txt', '.conf', '.gitignore', '.gitattributes')


def add(rel):
    p = os.path.join(ROOT, rel)
    s = open(p, encoding='utf-8', newline='').read()
    if MSG in s:
        return 'has'
    name = os.path.basename(rel)
    ext = os.path.splitext(rel)[1] if not name.startswith('.') else name
    lines = s.split('\n')

    def insert_at(i, text):
        lines.insert(i, text)

    if ext in ('.kt', '.kts', '.java', '.aidl', '.js'):
        insert_at(0, '// ' + MSG)
    elif ext in ('.c', '.h', '.css'):
        insert_at(0, '/* ' + MSG + ' */')
    elif ext in HASH:
        insert_at(1 if lines and lines[0].startswith('#!') else 0, '# ' + MSG)
    elif ext == '.xml':
        insert_at(1 if lines and lines[0].startswith('<?xml') else 0, '<!-- ' + MSG + ' -->')
    elif ext == '.html':
        insert_at(1 if lines and lines[0].lower().startswith('<!doctype') else 0, '<!-- ' + MSG + ' -->')
    elif ext == '.md':
        while lines and lines[-1] == '':
            lines.pop()
        lines += ['', '<!-- ' + MSG + ' -->', '']
    else:
        return 'unsupported'
    open(p, 'w', encoding='utf-8', newline='').write('\n'.join(lines))
    return 'added'


if __name__ == '__main__':
    files = sys.argv[1:]
    if files == ['--changed']:
        out = subprocess.run(['git', 'diff', '--name-only', '--diff-filter=AM', 'HEAD'], capture_output=True, text=True, cwd=ROOT).stdout.split('\n')
        files = [f for f in out if f and not f.startswith(FORK_OWN)]
    counts = {}
    for f in files:
        r = add(f)
        counts[r] = counts.get(r, 0) + 1
        if r == 'unsupported':
            print('UNSUPPORTED', f)
    print(counts)
