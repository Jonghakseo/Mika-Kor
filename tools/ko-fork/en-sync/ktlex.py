#!/usr/bin/env python3
"""Lexer for Kotlin / Java / AIDL / C-like sources that finds comment tokens exactly.

tokens(text, lang) -> list of (kind, start, end) covering the whole text without gaps:
  'code'  everything else
  'line'  a // comment, up to but not including the newline
  'block' a /* ... */ comment (nested in Kotlin)
  'str'   a string or char literal, including the code inside ${...} templates
Strings are lexed only so that // and /* inside them are not mistaken for comments.
"""
import sys


def tokens(s, lang='kt'):
    n = len(s)
    out = []
    kotlin = lang in ('kt', 'kts')
    nested = kotlin
    templates = kotlin
    triple = lang in ('kt', 'kts', 'java')

    def lex_block(i):
        depth = 1
        j = i + 2
        while j < n:
            if s.startswith('*/', j):
                depth -= 1
                j += 2
                if depth == 0:
                    return j
            elif nested and s.startswith('/*', j):
                depth += 1
                j += 2
            else:
                j += 1
        return n

    def lex_char(i):
        # i is at an opening quote; returns the end of the literal, or i + 1 when it is not one
        j = i + 1
        if j >= n or s[j] == '\n':
            return i + 1
        if s[j] == '\\':
            j += 2
            k = j
            while k < n and s[k] != "'" and s[k] != '\n' and k - j < 8:
                k += 1
            j = k
        else:
            j += 1
        if j < n and s[j] == "'":
            return j + 1
        return i + 1

    def lex_template(i):
        # just after "${"; returns the index after the matching "}"
        depth = 1
        while i < n:
            c = s[i]
            if c == '{':
                depth += 1
                i += 1
            elif c == '}':
                depth -= 1
                i += 1
                if depth == 0:
                    return i
            elif c == '"':
                i = lex_string(i + 3, True) if (triple and s.startswith('"""', i)) else lex_string(i + 1, False)
            elif c == "'":
                i = lex_char(i)
            elif c == '`' and kotlin:
                j = s.find('`', i + 1)
                nl = s.find('\n', i + 1)
                i = j + 1 if (j >= 0 and (nl < 0 or j < nl)) else i + 1
            elif s.startswith('//', i):
                j = s.find('\n', i)
                i = n if j < 0 else j
            elif s.startswith('/*', i):
                i = lex_block(i)
            else:
                i += 1
        return n

    def lex_string(i, raw):
        # i is just after the opening quote(s); returns the index after the closing quote(s)
        while i < n:
            c = s[i]
            if raw:
                if s.startswith('"""', i):
                    j = i + 3
                    while j < n and s[j] == '"':
                        j += 1
                    return j
                if templates and c == '$' and i + 1 < n and s[i + 1] == '{':
                    i = lex_template(i + 2)
                    continue
                i += 1
            else:
                if c == '\\':
                    i += 2
                    continue
                if c == '"':
                    return i + 1
                if c == '\n':
                    return i
                if templates and c == '$' and i + 1 < n and s[i + 1] == '{':
                    i = lex_template(i + 2)
                    continue
                i += 1
        return n

    i = 0
    code_start = 0

    def flush(to):
        if to > code_start:
            out.append(('code', code_start, to))

    while i < n:
        c = s[i]
        if c == '"':
            flush(i)
            j = lex_string(i + 3, True) if (triple and s.startswith('"""', i)) else lex_string(i + 1, False)
            out.append(('str', i, j))
            i = j
            code_start = i
        elif c == "'":
            j = lex_char(i)
            if j > i + 1:
                flush(i)
                out.append(('str', i, j))
                i = j
                code_start = i
            else:
                i += 1
        elif c == '`' and kotlin:
            # a backtick-quoted identifier may contain quotes or slashes
            j = s.find('`', i + 1)
            nl = s.find('\n', i + 1)
            i = j + 1 if (j >= 0 and (nl < 0 or j < nl)) else i + 1
        elif c == '/' and i + 1 < n and s[i + 1] == '/':
            flush(i)
            j = s.find('\n', i)
            j = n if j < 0 else j
            out.append(('line', i, j))
            i = j
            code_start = i
        elif c == '/' and i + 1 < n and s[i + 1] == '*':
            flush(i)
            j = lex_block(i)
            out.append(('block', i, j))
            i = j
            code_start = i
        else:
            i += 1
    flush(n)
    return out


def strip_comments(s, lang='kt'):
    """The text with every comment reduced to a marker that keeps the line structure.

    Two versions of a file whose comments differ only in wording give the same result.
    """
    parts = []
    for kind, a, b in tokens(s, lang):
        if kind == 'line':
            parts.append('//')
        elif kind == 'block':
            parts.append('/*' + '\n' * s.count('\n', a, b) + '*/')
        else:
            parts.append(s[a:b])
    return ''.join(parts)


def lang_of(path):
    if path.endswith('.kt'):
        return 'kt'
    if path.endswith('.kts'):
        return 'kts'
    if path.endswith('.java'):
        return 'java'
    return 'c'


if __name__ == '__main__':
    p = sys.argv[1]
    t = open(p, encoding='utf-8').read()
    for kind, a, b in tokens(t, lang_of(p)):
        if kind in ('line', 'block'):
            print(kind, a, b, repr(t[a:b][:100]))
