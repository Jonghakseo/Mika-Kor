"""Tests of the translation sync tools on a small throwaway repository: record, restore, apply and the upstream case.

Run: python3 -m unittest discover -s tools/ko-fork/en-sync -p 'test_*.py' -v
"""
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
NOTICE = 'Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.'

KT_ZH = '''package demo

/**
 * 计算总价。
 * 含运费,不含优惠。
 */
fun total(a: Int, b: Int): Int {
    // 先加运费
    // 再四舍五入
    val s = "// 不是注释"
    return a + b // 末尾注释
}

// 示例
fun one() = 1

// 例子
fun two() = 2

/** 按钮文字「确定」原样匹配 */
val OK = "确定"
'''

KT_EN = '''package demo

/**
 * Computes the total price.
 * Shipping included, discounts not.
 */
fun total(a: Int, b: Int): Int {
    // Add shipping first
    // then round
    val s = "// 不是注释"
    return a + b // trailing comment
}

// Example
fun one() = 1

// Example
fun two() = 2

/** The button text "确定" (OK) is matched as is */
val OK = "确定"
'''

DOC_ZH = '''# 设计

第一段说明。

```kotlin
val x = 1 // 代码块
```

- 列表项一
- [链接](../faq.md)
| 列 | 值 |
|---|---|
| 甲 | 1 |
'''

DOC_EN = '''# Design

The first paragraph.

```kotlin
val x = 1 // code block
```

- List item one
- [Link](../faq.en.md)
| Column | Value |
|---|---|
| A | 1 |
'''

SH_ZH = '''#!/bin/sh
# 打包脚本
echo "开始打包"  # 提示
'''

SH_EN = '''#!/bin/sh
# Packaging script
echo "开始打包"  # message
'''

YML_ZH = '''name: 问题反馈 / Bug report
description: 说明问题 / Describe the problem
body:
  - type: markdown
    attributes:
      value: |
        请先看常见问题。
        Please read the FAQ first.
'''

YML_EN = '''name: Bug report
description: Describe the problem
body:
  - type: markdown
    attributes:
      value: |
        Please read the FAQ first.
'''


class Repo:
    def __init__(self):
        self.dir = tempfile.mkdtemp(prefix='en-sync-test-')
        self.mem = os.path.join(self.dir, '.memory')
        self.env = dict(os.environ, EN_SYNC_ROOT=self.dir, EN_SYNC_MEMORY=self.mem)
        self.git('init', '-q', '-b', 'main')
        self.git('config', 'user.email', 't@example.com')
        self.git('config', 'user.name', 'test')
        with open(os.path.join(self.dir, '.gitignore'), 'w') as f:
            f.write('.memory/\n')

    def git(self, *args):
        return subprocess.run(['git', *args], cwd=self.dir, check=True, capture_output=True, text=True).stdout

    def write(self, rel, text):
        p = os.path.join(self.dir, rel)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, 'w', encoding='utf-8', newline='') as f:
            f.write(text)

    def read(self, rel):
        with open(os.path.join(self.dir, rel), encoding='utf-8', newline='') as f:
            return f.read()

    def commit(self, msg):
        self.git('add', '-A')
        self.git('commit', '-qm', msg)
        return self.git('rev-parse', 'HEAD').strip()

    def tool(self, script, *args):
        r = subprocess.run([sys.executable, os.path.join(HERE, script), *args], cwd=self.dir, env=self.env,
                           capture_output=True, text=True)
        if r.returncode:
            raise AssertionError(f'{script} {" ".join(args)} failed:\n{r.stdout}\n{r.stderr}')
        return r.stdout

    def close(self):
        shutil.rmtree(self.dir, ignore_errors=True)


def without_notice(text):
    lines = [ln for ln in text.split('\n') if NOTICE not in ln]
    return '\n'.join(lines).rstrip('\n') + '\n'


class EnSyncTest(unittest.TestCase):
    def setUp(self):
        self.r = Repo()
        r = self.r
        r.write('app/Demo.kt', KT_ZH)
        r.write('docs/dev/design.md', DOC_ZH)
        r.write('tools/pack.sh', SH_ZH)
        r.write('.github/ISSUE_TEMPLATE/bug.yml', YML_ZH)
        self.zh = r.commit('Chinese')
        # the translators' result, with the fork's notice as the tools add it
        r.write('app/Demo.kt', KT_EN)
        r.write('docs/dev/design.md', DOC_EN)
        r.write('tools/pack.sh', SH_EN)
        r.write('.github/ISSUE_TEMPLATE/bug.yml', YML_EN)
        r.tool('addnotice.py', 'app/Demo.kt', 'docs/dev/design.md', 'tools/pack.sh', '.github/ISSUE_TEMPLATE/bug.yml')
        self.rec_cmt = r.tool('cmt.py', 'record', self.zh)
        self.rec_lines = r.tool('lines.py', 'record', self.zh)
        self.en = r.commit('English')

    def tearDown(self):
        self.r.close()

    def test_record_sees_every_file(self):
        self.assertIn('record: 1 files, 6 translated units', self.rec_cmt)
        self.assertIn('2 ambiguous units in 1 files', self.rec_cmt)  # 示例 and 例子 both became "Example"
        self.assertIn('2 files line for line, 1 whole files', self.rec_lines)

    def test_restore_gives_the_chinese_back_and_apply_the_english(self):
        r = self.r
        r.tool('cmt.py', 'restore')
        r.tool('lines.py', 'restore')
        for rel, zh in (('app/Demo.kt', KT_ZH), ('docs/dev/design.md', DOC_ZH), ('tools/pack.sh', SH_ZH),
                        ('.github/ISSUE_TEMPLATE/bug.yml', YML_ZH)):
            self.assertEqual(without_notice(r.read(rel)), zh, rel)
            self.assertIn(NOTICE, r.read(rel), rel)
        r.tool('cmt.py', 'apply')
        r.tool('lines.py', 'apply')
        self.assertEqual(r.git('status', '--short'), '')

    def test_upstream_change_keeps_known_translations(self):
        r = self.r
        r.tool('cmt.py', 'restore')
        r.tool('lines.py', 'restore')
        # what an upstream merge brings: lines added above, a changed comment, a changed document line, a new comment
        kt = r.read('app/Demo.kt').replace('// 先加运费\n', '// 先加运费和税\n').replace('fun one() = 1\n', 'fun one() = 1\n\n// 新函数\nfun three() = 3\n')
        r.write('app/Demo.kt', kt)
        doc = r.read('docs/dev/design.md').replace('# 设计\n', '# 设计\n\n新增的一段。\n\n另一段。\n').replace('- 列表项一\n', '- 列表项一(改过)\n')
        r.write('docs/dev/design.md', doc)
        r.tool('cmt.py', 'apply')
        out = r.tool('lines.py', 'apply')
        kt = r.read('app/Demo.kt')
        self.assertIn('Computes the total price.', kt)
        self.assertIn('// 先加运费和税\n    // 再四舍五入', kt)  # a unit with a changed line stays Chinese as a whole
        self.assertIn('// 新函数', kt)
        self.assertEqual(kt.count('// Example'), 2)
        doc = r.read('docs/dev/design.md')
        for line in ('# Design', 'The first paragraph.', '- [Link](../faq.en.md)', '| A | 1 |', 'val x = 1 // code block'):
            self.assertIn(line, doc)
        self.assertIn('新增的一段。', doc)
        self.assertIn('- 列表项一(改过)', doc)
        self.assertIn('3 lines left to translate: docs/dev/design.md', out)
        self.assertIn('2 without a translation', r.tool('cmt.py', 'stats'))
        self.assertIn('3 lines to translate', r.tool('lines.py', 'stats'))
        self.assertIn('3 lines to translate', r.tool('doc.py', 'list'))

    def test_a_second_round_keeps_the_first_rounds_lines(self):
        r = self.r
        r.write('docs/dev/design.md', r.read('docs/dev/design.md').replace('```kotlin\n', '```kotlin\n// 新的一行\n'))
        partial = r.commit('upstream adds a Chinese line to the English document')
        r.write('docs/dev/design.md', r.read('docs/dev/design.md').replace('// 新的一行', '// a new line'))
        r.tool('lines.py', 'record', partial)
        r.tool('lines.py', 'restore')
        doc = without_notice(r.read('docs/dev/design.md'))
        self.assertEqual(doc, DOC_ZH.replace('```kotlin\n', '```kotlin\n// 新的一行\n'))

    def test_hand_fix_is_recorded(self):
        r = self.r
        r.write('app/Demo.kt', r.read('app/Demo.kt').replace('// trailing comment', '// a trailing comment'))
        r.write('docs/dev/design.md', r.read('docs/dev/design.md').replace('The first paragraph.', 'The opening paragraph.'))
        r.tool('cmt.py', 'record', 'HEAD', 'app/Demo.kt')
        r.tool('lines.py', 'record', 'HEAD', 'docs/dev/design.md')
        r.commit('fix two translations')
        r.tool('cmt.py', 'restore')
        r.tool('lines.py', 'restore')
        self.assertEqual(without_notice(r.read('app/Demo.kt')), KT_ZH)
        self.assertEqual(without_notice(r.read('docs/dev/design.md')), DOC_ZH)
        r.tool('cmt.py', 'apply')
        r.tool('lines.py', 'apply')
        self.assertEqual(r.git('status', '--short'), '')
        self.assertIn('// a trailing comment', r.read('app/Demo.kt'))

    def test_fixing_a_comment_shared_by_two_files(self):
        r = self.r
        r.write('app/Two.kt', 'package demo\n\n// 先加运费\n// 再四舍五入\nval y = 2\n')
        zh2 = r.commit('another Chinese file')
        r.write('app/Two.kt', 'package demo\n\n// Add shipping first\n// then round\nval y = 2\n')
        r.tool('cmt.py', 'record', zh2)
        r.commit('its translation')
        r.write('app/Demo.kt', r.read('app/Demo.kt').replace('// Add shipping first', '// Add the shipping fee first'))
        r.tool('cmt.py', 'record', 'HEAD', 'app/Demo.kt')
        r.commit('a better translation in one of the two files')
        self.assertIn('restore: 2 files changed, 0 skipped\n', r.tool('cmt.py', 'restore'))
        self.assertEqual(without_notice(r.read('app/Demo.kt')), KT_ZH)
        self.assertIn('// 先加运费\n// 再四舍五入', r.read('app/Two.kt'))
        r.tool('cmt.py', 'apply')
        self.assertIn('// Add the shipping fee first', r.read('app/Two.kt'))

    def test_quoted_chinese_and_code_are_left_alone(self):
        r = self.r
        kt = r.read('app/Demo.kt')
        self.assertIn('val s = "// 不是注释"', kt)
        self.assertIn('val OK = "确定"', kt)
        self.assertIn('echo "开始打包"', r.read('tools/pack.sh'))
        self.assertIn('verify: 1 changed source files', r.tool('cmt.py', 'verify', self.zh))

    def test_accept_and_twins(self):
        r = self.r
        r.write('docs/guide.md', '# 指南\n\n这是中文说明。\n')
        r.write('docs/guide.en.md', '# Guide\n\nThis is the English guide.\n')
        r.write('README.md', '# Demo\n\nEnglish · [简体中文](docs/readme/README.zh-CN.md)\n')
        out = r.tool('lines.py', 'stats')
        self.assertIn('TWIN (an English version exists; delete this Chinese one): docs/guide.md', out)
        self.assertIn('README.md', out)
        r.tool('lines.py', 'accept', 'README.md')
        self.assertNotIn('README.md', r.tool('lines.py', 'stats'))


if __name__ == '__main__':
    unittest.main()
