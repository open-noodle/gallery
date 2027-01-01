#!/usr/bin/env python3
"""Compares the builds that run.py or ios.py measured.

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

# What a journey waits for: (Android's and iOS's journey, the time's name, what it is). iOS's journeys begin with a capital.
WAITS = [
    ('searchFilter', 'results', 'Search by a filter, results'), ('searchName', 'results', 'Search by a file name, results'),
    ('map', 'map', 'Map, open'), ('place', 'places', 'Places, open'), ('place', 'place', 'A place, open'),
    ('people', 'people', 'People, open'), ('people', 'person', 'A person, open'),
    ('album', 'albums', 'Albums, open'), ('album', 'album', 'An album of 10,000, open'),
    ('space', 'spaces', 'Spaces, open'), ('space', 'space', 'A space of 20,000, open'), ('memories', 'memory', 'A memory, open'),
    ('libraryPages', 'favorites', 'Favorites, open'), ('libraryPages', 'trash', 'Trash, open'), ('libraryPages', 'folders', 'Folders, open'),
]
MOVES = [
    ('timelineFling', 'Fling'), ('timelineScrub', 'Scrub'), ('photoAndDetails', 'Photo and details'), ('searchFilter', 'Search by a filter'),
    ('searchName', 'Search by a file name'), ('map', 'Map'), ('place', 'Places'), ('people', 'People'), ('album', 'Album'), ('space', 'Space'),
    ('memories', 'Memories'), ('libraryPages', 'Library pages'),
]
XCTEST = 'com.apple.dt.XCTMetric_'

ANDROID = [
    ('firstSync', 'syncMs', 'First sync, ms', 1),
    ('firstSync', 'peakPssMb', 'First sync, peak memory, MB', 1),
    ('coldStart', 'timeToInitialDisplayMs', 'Cold start, first frame, ms', 1),
    ('coldStart', 'timeToFullDisplayMs', 'Cold start, first photos, ms', 1),
    *((journey, f'realbench:{name}SumMs', f'{what}, ms', 1) for journey, name, what in WAITS),
    *((journey, metric, f'{name}, {what}', 1) for journey, name in MOVES for metric, what in (
        ('frameDurationCpuMs:p50', 'frame, median, ms'), ('frameDurationCpuMs:p99', 'frame, 99th percentile, ms'),
        ('lateFramesPercent', 'frames shown late or dropped, %'), ('latestFrameMs', 'slowest of them, ms'), ('memoryRssAnonMaxKb', 'memory, KB'),
    )),
]
IOS = [
    ('FirstSync', 'syncMs', 'First sync, ms', 1),
    ('ColdStart', f'{XCTEST}ApplicationLaunch-AppLaunch.duration', 'Cold start, first frame, ms', 1000),
    *((journey[0].upper() + journey[1:], f'{name}Ms', f'{what}, ms', 1) for journey, name, what in WAITS),
    *((journey[0].upper() + journey[1:], metric, f'{name}, {what}', scale) for journey, name in MOVES for metric, what, scale in (
        ('lateFrames', 'late frames', 1), ('lateMsPerS', 'late, ms per s', 1), ('latestFrameMs', 'latest frame, ms', 1),
        (f'{XCTEST}Memory-de.opennoodle.gallery.preview.physical', 'memory, MB', 1 / 1024),
        # Hardly the journey's: the launch takes most, and it is not in the passes.
        (f'{XCTEST}Memory-de.opennoodle.gallery.preview.physical_peak', 'most memory since the launch, MB', 1 / 1024),
        (f'{XCTEST}CPU-de.opennoodle.gallery.preview.time', 'processor, s', 1),
    )),
]


def passes(result, journey, metric, scale):
    """(the first pass or None, the counted ones), or None for what was not measured."""
    kept = result['journeys'].get(journey, {}).get(metric)
    if not kept:
        return None
    if isinstance(kept, dict):  # iOS
        first, counted = kept.get('first'), kept['values']
    else:
        first, counted = (None, kept) if len(kept) == 1 else (kept[0], kept[1:])
        # Which pass is missing is not known, so none is called the first.
        if missing(result, journey, metric):
            first, counted = None, kept
    return None if first is None else first * scale, [value * scale for value in counted]


def missing(result, journey, metric):
    kept = result['journeys'].get(journey, {})
    if not isinstance(kept.get(metric), list):
        return 0
    return max(len(runs) for runs in kept.values()) - len(kept[metric])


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
    for key in ('library', 'driver'):
        if len({str(r.get(key)) for r in results}) > 1:
            raise SystemExit(f'not comparable, the results have another {key} each: put them in folders of their own')
    commits = [r['commit'] for r in results]
    base = max(commits, key=lambda commit: (commits.count(commit), -commits.index(commit)))
    others = [k for k, commit in enumerate(commits) if commit != base]
    heads = [r['ref'][:11] for r in results] + [f"{results[k]['ref'][:11]} is" for k in others]
    lines = [f"| | {' | '.join(heads)} |", f"| --- |{' ---: |' * len(results)}{' --- |' * len(others)}"]

    def row(name, values):
        repeated = [v for v, commit in zip(values, commits) if commit == base]
        said = ['-' if values[k] is None or None in repeated else verdict(repeated, values[k]) for k in others]
        lines.append(f"| {name} | {' | '.join([shown(v) for v in values] + said)} |")

    for journey, metric, name, scale in [*ANDROID, *IOS]:
        found = [passes(result, journey, metric, scale) for result in results]
        if any(found):
            if gone := max(missing(result, journey, metric) for result in results):
                name += f' ({gone} pass missing)'
            row(name, [statistics.median(p[1]) if p else None for p in found])
            if any(p and p[0] is not None for p in found):
                row(f'{name}, first pass', [p[0] if p else None for p in found])
    return '\n'.join(lines)


if __name__ == '__main__':
    files = sorted(pathlib.Path(sys.argv[1]).glob('*.json'), key=lambda path: int(path.name.partition('-')[0]))
    print(table([json.loads(path.read_text()) for path in files]))
