#!/usr/bin/env python3
"""앱 화면 문구의 중국어·영어 대응표를 만든다(번역자가 화면 문구의 영어 표기를 찾을 때 쓴다).
사용: uistrings.py > <작업 폴더>/ui-strings.tsv   (열: 중국어, 영어, 문구 키)"""
import glob
import os
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from common import ROOT  # noqa: E402

RES = os.path.join(ROOT, 'app/src/main/res')


def strings(folder):
    out = {}
    for f in sorted(glob.glob(os.path.join(RES, folder, 'strings*.xml'))):
        for el in ET.parse(f).getroot():
            if el.tag == 'string' and el.get('name'):
                out[el.get('name')] = ''.join(el.itertext()).strip()
    return out


en, zh = strings('values'), strings('values-zh')
rows = sorted((zh[k], en[k], k) for k in zh if k in en and zh[k] and en[k])
for z, e, k in rows:
    print(f'{z}\t{e}\t{k}'.replace('\n', ' '))
print(f'{len(rows)} strings', file=sys.stderr)
