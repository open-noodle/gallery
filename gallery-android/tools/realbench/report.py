#!/usr/bin/env python3
"""Compares the builds that run.py measured.

  report.py FOLDER           a Markdown table of the results in the folder, in the order they were measured

The build that was measured twice is what the others are compared with; the distance between its two measurements is the noise. The
first pass of a journey, which finds nothing in the caches, stands apart from the later ones, whose median is given.
"""
import json
import pathlib
import statistics
import sys

# Two measurements can lie close together by luck.
LEAST_NOISE = .05

ROWS = [
    ('firstSync', 'syncMs', 'First sync, ms'),
    ('firstSync', 'peakPssMb', 'First sync, peak memory, MB'),
    ('coldStart', 'timeToInitialDisplayMs', 'Cold start, first frame, ms'),
    ('coldStart', 'timeToFullDisplayMs', 'Cold start, first photos, ms'),
    ('searchFilter', 'realbench:resultsSumMs', 'Search by a filter, results, ms'),
    ('searchName', 'realbench:resultsSumMs', 'Search by a file name, results, ms'),
    *((journey, metric, f'{name}, {what}') for journey, name in (
        ('timelineFling', 'Fling'), ('timelineScrub', 'Scrub'), ('photoAndDetails', 'Photo and details'),
        ('searchFilter', 'Search by a filter'), ('searchName', 'Search by a file name'),
    ) for metric, what in (
        ('frameDurationCpuMs:p50', 'frame, median, ms'), ('frameDurationCpuMs:p99', 'frame, 99th percentile, ms'),
        ('lateFramesPercent', 'frames shown late or dropped, %'), ('latestFrameMs', 'slowest of them, ms'), ('memoryRssAnonMaxKb', 'memory, KB'),
    )),
]


def verdict(repeated, other):
    """`repeated` are the measurements of the build named twice. Every metric is better when smaller."""
    if len(repeated) < 2:
        return 'no repeat'
    middle = statistics.mean(repeated)
    noise = max(max(repeated) - min(repeated), LEAST_NOISE * abs(middle))
    if abs(other - middle) <= noise:
        return 'within noise'
    return 'slower' if other > middle else 'faster'


def shown(value):
    return '-' if value is None else f'{value:.0f}' if abs(value) >= 100 else f'{value:.3g}'


def table(results):
    commits = [r['commit'] for r in results]
    base = max(commits, key=lambda commit: (commits.count(commit), -commits.index(commit)))
    others = [k for k, commit in enumerate(commits) if commit != base]
    heads = [r['ref'][:11] for r in results] + [f"{results[k]['ref'][:11]} is" for k in others]
    lines = [f"| | {' | '.join(heads)} |", f"| --- |{' ---: |' * len(results)}{' --- |' * len(others)}"]

    def row(name, values):
        repeated = [v for v, commit in zip(values, commits) if commit == base]
        said = ['-' if values[k] is None or None in repeated else verdict(repeated, values[k]) for k in others]
        lines.append(f"| {name} | {' | '.join([shown(v) for v in values] + said)} |")

    for journey, metric, name in ROWS:
        passes = [r['journeys'].get(journey, {}).get(metric) for r in results]
        if not any(passes):
            continue
        if max(len(p or []) for p in passes) == 1:
            row(name, [p[0] if p else None for p in passes])
        else:
            row(name, [statistics.median(p[1:]) if p else None for p in passes])
            row(f'{name}, first pass', [p[0] if p else None for p in passes])
    return '\n'.join(lines)


if __name__ == '__main__':
    files = sorted(pathlib.Path(sys.argv[1]).glob('*.json'), key=lambda path: int(path.name.partition('-')[0]))
    print(table([json.loads(path.read_text()) for path in files]))
