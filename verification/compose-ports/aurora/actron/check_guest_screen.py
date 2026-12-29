#!/usr/bin/env python3
"""Fail-closed OCR assertion for the existing disposable Aurora Compose smoke UI."""

import argparse
import csv
from dataclasses import dataclass
import io
import math
from pathlib import Path
import re


@dataclass(frozen=True)
class Word:
    text: str
    left: int
    top: int
    width: int
    height: int
    confidence: float


def parse_screen(tsv):
    lines = {}
    for row in csv.DictReader(io.StringIO(tsv), delimiter='\t'):
        if row['level'] != '5' or not row['text'].strip():
            continue
        key = tuple(row[name] for name in ('page_num', 'block_num', 'par_num', 'line_num'))
        word = Word(row['text'], int(row['left']), int(row['top']), int(row['width']),
                    int(row['height']), float(row['conf']))
        if (word.width <= 0 or word.height <= 0 or word.left < 0 or word.top < 0
                or not math.isfinite(word.confidence) or not 0 <= word.confidence <= 100):
            raise ValueError('invalid OCR geometry')
        lines.setdefault(key, []).append(word)
    return tuple(tuple(sorted(line, key=lambda word: word.left)) for line in lines.values())


def tokens(line):
    # Arrows/punctuation are not reliable in OCR. Exact labels and ordering are.
    return tuple(re.findall(r'[a-z0-9]+', ' '.join(word.text for word in line).casefold()))


def verify_screen(screen, count):
    if count not in (0, 1, 2):
        raise ValueError('unsupported completion count')
    entries = [(tokens(line), line) for line in screen]
    counts = [label for label, _ in entries if label and label[0] == 'runs']
    if counts != [('runs', str(count))]:
        raise ValueError(f'expected exactly one Runs: {count} label')
    status = ('ready',) if count == 0 else ('actron', 'verified')
    statuses = [label for label, _ in entries
                if label == ('ready',) or label and label[0] in ('actron', 'running')]
    if statuses != [status]:
        raise ValueError(f'expected exactly one {status} status')
    phases = [label for label, _ in entries if label and label[0] in ('idle', 'loading', 'done')]
    expected_phases = [('idle', 'loading', 'done')] if count else []
    if phases != expected_phases:
        raise ValueError('expected no phases initially or complete ordered Idle → Loading → Done')
    buttons = [line[0] for label, line in entries if label == ('run',) and len(line) == 1]
    if len(buttons) != 1 or buttons[0].confidence < 60:
        raise ValueError('expected one high-confidence Run button')
    button = buttons[0]
    return button.left + button.width // 2, button.top + button.height // 2


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('tsv', type=Path)
    parser.add_argument('count', type=int, choices=(0, 1, 2))
    args = parser.parse_args()
    try:
        x, y = verify_screen(parse_screen(args.tsv.read_text(encoding='utf-8')), args.count)
    except (ValueError, KeyError) as error:
        parser.exit(1, f'{error}\n')
    print(x, y)


if __name__ == '__main__':
    main()
