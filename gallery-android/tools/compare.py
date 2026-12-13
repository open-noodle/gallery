#!/usr/bin/env python3
"""The performance gate.

  compare.py check TAG [--baseline TAG]   medians against bench/budgets.toml and against the baseline beyond the noise
  compare.py noise TAG                    measures the noise of ten runs of one build into bench/noise.toml
  compare.py ci --base REF                what CI runs: a branch that touches code a scene covers has results, and they pass

Exits with 0 when everything passes, 1 when something fails, 2 when there is nothing to compare.
"""
import argparse
import datetime
import fnmatch
import hashlib
import itertools
import json
import math
import pathlib
import re
import statistics
import subprocess
import sys
import tomllib

BENCH = pathlib.Path(__file__).resolve().parent.parent / 'bench'
CLASSES = ('phone', 'tablet')
ENOUGH = 3

# What a scene is compared by. gap: longest time without a frame, ms. over33: percent of frames over 33 ms. total, ui and
# issue: 95th percentiles, ms. stalls: main-thread stalls. objects: allocations per frame in our drawing code.
TIMED = ('gap', 'over33', 'total', 'ui', 'issue')
COUNTED = ('stalls', 'objects')
# Metrics a run may lack: a counted pass that drew no frames of our drawing code has no allocations per frame.
OPTIONAL = ('objects',)
UNITS = {'gap': 'ms', 'over33': '%', 'total': 'ms', 'ui': 'ms', 'issue': 'ms', 'stalls': '', 'objects': '/frame', 'pss': 'MB', 'wait': 'ms'}


class Unusable(Exception):
    """Nothing to compare: not a pass, not a regression."""


def load_toml(path):
    try:
        return tomllib.loads(pathlib.Path(path).read_text())
    except (OSError, tomllib.TOMLDecodeError) as e:
        raise Unusable(f'{path}: {e}')


# ---- reading runs -----------------------------------------------------------------------------------------------------


class Run:
    def __init__(self, path):
        self.path = path
        self.name = f'{path.parent.parent.name}/{path.parent.name}/{path.name}'
        try:
            records = [json.loads(line) for line in path.read_text().splitlines() if line.strip()]
        except (OSError, ValueError) as e:
            raise Unusable(f'{path}: {e}')
        self.records = records
        self.complete = bool(records) and records[-1] == {'type': 'result', 'ok': True}
        self.device = next((r for r in records if r['type'] == 'device'), {})
        self.facts = next((r['facts'] for r in records if r['type'] == 'start'), {})
        # The scenes the bench meant to play on this device; a run from before the list was recorded meant them all.
        planned = next((r.get('scenes') for r in records if r['type'] == 'start'), None)
        self.planned = set(planned) if planned is not None else None
        self.kind = self.device.get('class', '?')
        self.screen = {k: self.facts.get(k) for k in ('window', 'density', 'hz')}
        self.kinds = {r['name']: r['kind'] for r in records if r['type'] == 'scene'}
        self.metrics = self._metrics()

    def _metrics(self):
        """{scene: {metric: value}}, the worse of the timed passes."""
        out = {}

        def worst(scene, metric, value):
            m = out.setdefault(scene, {})
            m[metric] = max(m.get(metric, -math.inf), value)

        for r in self.records:
            if r['type'] == 'scene' and r['counted']:
                d = r.get('drawing')
                if d and d['frames']:
                    worst(r['name'], 'objects', d['objects'] / d['frames'])
            elif r['type'] == 'scene':
                worst(r['name'], 'gap', r['gap'])
                worst(r['name'], 'over33', 100 * r['over33'] / max(1, r['frames']))
                for stage in ('total', 'ui', 'issue'):
                    worst(r['name'], stage, r[stage][1])
                worst(r['name'], 'stalls', len(r['stalls']))
            elif r['type'] == 'wait':
                worst(f"wait: {r['name']}", 'wait', math.inf if r['timedOut'] else r['ms'])
            elif r['type'] == 'meminfo':
                worst('(whole run)', 'pss', r['pssMb'])
            elif r['type'] == 'memory':
                worst('(whole run)', 'pss', r['pssMb'])
        return out


class Results:
    """One device's runs of one tag."""

    def __init__(self, runs):
        self.runs = runs
        self.kind = runs[0].kind
        self.model = runs[0].device.get('model', '?')
        plans = [r.planned for r in runs]
        self.planned = None if None in plans else set().union(*plans)
        self.kinds = {}
        for r in runs:
            self.kinds.update(r.kinds)
        names = list(dict.fromkeys(name for r in runs for name in r.metrics))
        # A scene that one run lacks is missing: a median of the rest would hide what made it disappear.
        self.missing = [n for n in names if any(n not in r.metrics for r in runs)]
        # Allocations are known only from a counted pass that drew our frames: the runs that did decide, not a missing one as infinity.
        def median(n, m):
            values = [r.metrics[n][m] for r in runs if m in r.metrics[n]] if m in OPTIONAL else [r.metrics[n].get(m, math.inf) for r in runs]
            return statistics.median(values)

        self.median = {
            n: {m: median(n, m) for m in dict.fromkeys(m for r in runs for m in r.metrics[n])}
            for n in names if n not in self.missing
        }


def read_tag(results, tag):
    """{class: Results}, whatever the devices are called."""
    root = pathlib.Path(results) / tag
    out, broken = {}, []
    for device in sorted(p for p in root.iterdir() if p.is_dir()) if root.is_dir() else []:
        runs = [Run(p) for p in sorted(device.glob('run-*.jsonl'), key=number)]
        broken += [f'{r.name} is not a finished run' for r in runs if not r.complete]
        runs = [r for r in runs if r.complete]
        if not runs:
            continue
        if len({r.kind for r in runs}) > 1 or runs[0].kind in out:
            raise Unusable(f'{tag}: two devices of one class in {device.name}')
        out[runs[0].kind] = Results(runs)
    if not out:
        raise Unusable(f'no results for {tag} in {results}')
    return out, broken


def number(path):
    return int(re.search(r'(\d+)', path.stem).group(1))


# ---- judging ----------------------------------------------------------------------------------------------------------


class Verdict:
    def __init__(self):
        self.failures, self.warnings, self.notes, self.known = [], [], [], []

    def fail(self, device, scene, text):
        self.failures.append(f'FAIL {device:6} {scene:18} {text}')

    def warn(self, device, scene, text):
        self.warnings.append(f'WARN {device:6} {scene:18} {text}')

    def note(self, text):
        self.notes.append(text)


def budget(budgets, device, scene, kind, metric):
    own = budgets.get(device, {}).get('scenes', {}).get(scene, {})
    limit = own.get(metric, budgets['kinds'][kind].get(metric) if kind else None)
    return limit


def misses(metric, value, limit):
    """Percentages stay under their budget. Gaps come in whole frames, four of which are 33.3 ms: they count in whole ms."""
    if metric == 'over33':
        return value >= limit
    return (round(value) if metric == 'gap' else value) > limit


def noise_of(noise, budgets, device, scene, metric):
    return max(budgets.get('floors', {}).get(metric, 0), noise.get(device, {}).get(scene, {}).get(metric, 0))


def judge(new, old, budgets, noise, verdict, classes=CLASSES):
    """Both are {class: Results}; `old` may lack a device."""
    for device in classes:
        if device in noise.get('preliminary', []):
            verdict.note(f'{device}: its noise is preliminary, regressions only warn (bench/README.md)')
        if device not in new:
            verdict.fail(device, '', f'no results from a {device}')
            continue
        n = new[device]
        if len(n.runs) < ENOUGH:
            verdict.fail(device, '', f'{len(n.runs)} runs, the gate takes the median of {ENOUGH}')
            continue
        for kind in set(n.kinds.values()):
            if kind not in budgets['kinds']:
                raise Unusable(f'no budget for scenes of kind {kind}')
        for r in n.runs:
            if r.facts.get('debuggable') != 'false':
                verdict.fail(device, '', f'{r.name} measured a debuggable build')
        o = old.get(device)
        if o:
            comparable(device, n, o, verdict)
        for scene in dict.fromkeys([*(o.median if o else {}), *(o.missing if o else []), *n.missing]):
            if scene not in n.median:
                verdict.fail(device, scene, 'missing' if scene not in n.missing else 'missing from at least one run')
        for scene, metrics in n.median.items():
            judge_scene(device, scene, metrics, n, o, budgets, noise, verdict)


def comparable(device, n, o, verdict):
    screens = {tuple(r.screen.items()) for r in n.runs + o.runs}
    if len(screens) > 1 or n.model != o.model:
        shown = ', '.join(sorted({f"{r.device.get('model')} {r.screen['window']} {r.screen['hz']} Hz" for r in n.runs + o.runs}))
        verdict.fail(device, '', f'not the same device and screen as the baseline: {shown}')
    if {r.device.get('fingerprint') for r in n.runs} != {r.device.get('fingerprint') for r in o.runs}:
        verdict.note(f'{device}: the system was updated since the baseline')
    variants = {r.facts.get('variant') for r in n.runs} - {r.facts.get('variant') for r in o.runs}
    if variants:
        verdict.note(f'{device}: variant {", ".join(map(str, variants))}, which the baseline is not')


def judge_scene(device, scene, metrics, n, o, budgets, noise, verdict):
    kind = n.kinds.get(scene)
    old = o.median.get(scene) if o else None
    for metric, value in metrics.items():
        unit = UNITS[metric]
        if metric == 'wait' and value == math.inf:
            verdict.fail(device, scene, 'gave up waiting')
            continue
        limit = budgets.get(device, {}).get('pss') if metric == 'pss' else budget(budgets, device, scene, kind, metric)
        if limit is not None and misses(metric, value, limit):
            known = budgets.get(device, {}).get('known', {}).get(scene, {})
            text = f'{metric} {value:.4g}{unit}, budget {limit:g}{unit}'
            if metric in known and not misses(metric, value, known[metric]):
                verdict.known.append(f'KNOWN MISS {device:6} {scene:18} {text}, up to {known[metric]:g} until {known["until"]}')
            else:
                verdict.fail(device, scene, text)
        if old is None or metric not in old or metric in COUNTED:
            continue
        room = noise_of(noise, budgets, device, scene, metric)
        if value > old[metric] + room:
            # What the noise is worth is not known yet there, so it can point at something and not decide.
            say = verdict.warn if device in noise.get('preliminary', []) else verdict.fail
            say(device, scene, f'{metric} {value:.4g}{unit}, baseline {old[metric]:.4g} and noise {room:.3g}')


# ---- showing ----------------------------------------------------------------------------------------------------------


def table(new, old, noise, budgets):
    """One row a scene. Each cell: value, and in brackets how far from the baseline in units of what noise explains."""
    for device in CLASSES:
        if device not in new:
            continue
        n, o = new[device], old.get(device)
        print(f'\n{device}: {n.model}, {len(n.runs)} runs' + (f', baseline {len(o.runs)} runs' if o else ', no baseline'))
        print(f"  {'scene':20}" + ''.join(f'{m + " " + UNITS[m]:>17}' for m in TIMED) + f"{'stalls':>8}{'objects':>9}")
        for scene, metrics in n.median.items():
            was = o.median.get(scene, {}) if o else {}
            if 'gap' not in metrics:
                for m, v in metrics.items():
                    room = noise_of(noise, budgets, device, scene, m)
                    print(f'  {scene:20}{cell(v, was.get(m), room):>17} {m} {UNITS[m]}')
                continue
            row = ''.join(f'{cell(metrics[m], was.get(m), noise_of(noise, budgets, device, scene, m)):>17}' for m in TIMED)
            new_scene = '  new' if o and not was else ''
            objects = f"{metrics['objects']:.2f}" if 'objects' in metrics else '-'
            print(f"  {scene:20}{row}{metrics['stalls']:>8g}{objects:>9}{new_scene}")


def cell(value, was, room):
    if was is None:
        return f'{value:.1f}'
    return f'{value:.1f} ({value - was:+.1f}/{room:.1f})'


def show(verdict):
    print()
    for line in verdict.notes:
        print(f'note {line}')
    for line in verdict.known + verdict.warnings + verdict.failures:
        print(line)
    print('FAIL' if verdict.failures else 'PASS')
    return 1 if verdict.failures else 0


# ---- commands ---------------------------------------------------------------------------------------------------------


def check(bench, tag, baseline=None, classes=CLASSES):
    budgets = load_toml(bench / 'budgets.toml')
    noise = load_toml(bench / 'noise.toml') if (bench / 'noise.toml').exists() else {}
    baseline = baseline or budgets['gate']['baseline']
    verdict = Verdict()
    new, broken = read_tag(bench / 'results', tag)
    old, _ = read_tag(bench / 'results', baseline)
    for b in broken:
        verdict.fail('', '', b)
    judge(new, old, budgets, noise, verdict, classes)
    print(f'{tag} against {baseline}. Each cell: median of the runs, and (change from the baseline/what noise explains).')
    table(new, old, noise, budgets)
    return show(verdict)


def spread(values, pick=ENOUGH):
    """How much worse the median of `pick` runs can look than that of `pick` others of the same build: the 99th percentile
    over every two disjoint picks."""
    picks = [(sum(1 << k for k in p), statistics.median(values[k] for k in p)) for p in itertools.combinations(range(len(values)), pick)]
    return percentile([abs(ma - mb) for (a, ma), (b, mb) in itertools.combinations(picks, 2) if not a & b])


def percentile(differences):
    differences.sort()
    return differences[math.ceil(.99 * len(differences)) - 1] if differences else 0


# Runs of one session follow each other; a break longer than a run and a cooldown starts another.
SESSION_BREAK = datetime.timedelta(minutes=12)


def sessions(runs):
    """The runs in groups of one session each, by when they started."""
    out = []
    before = None
    for r in runs:
        at = r.device.get('at')
        at = datetime.datetime.fromisoformat(at) if at else None
        if not out or (at and before and at - before > SESSION_BREAK):
            out.append([])
        out[-1].append(r)
        before = at
    return out


def between(groups, value):
    """How far two sessions of one build are apart. A branch's three runs are one session, and so is its baseline."""
    middles = [statistics.median(value(r) for r in g) for g in groups]
    return percentile([abs(a - b) for a, b in itertools.combinations(middles, 2)])


def noise_command(bench, tag, classes=CLASSES):
    results, broken = read_tag(bench / 'results', tag)
    results = {d: r for d, r in results.items() if d in classes}
    old = load_toml(bench / 'noise.toml') if (bench / 'noise.toml').exists() else {}
    counts = {len(r.runs) for r in results.values()}
    if broken or not counts or min(counts) < 2 * ENOUGH:
        raise Unusable(f'{tag}: the noise needs at least {2 * ENOUGH} finished runs, better ten. {" ".join(broken)}')
    tables, tags = {}, {}
    for device in CLASSES:
        if device not in results:
            # Measured another time, and still what it was.
            if device in old:
                tables[device], tags[device] = old[device], old.get('tags', {}).get(device, old.get('tag'))
            continue
        r = results[device]
        if r.missing:
            raise Unusable(f'{tag}: {", ".join(r.missing)} missing from at least one run')
        groups = sessions(r.runs)
        print(f'\n{device}: {r.model}, {len(r.runs)} runs in {len(groups)} sessions. median, lowest to highest, noise')
        tables[device], tags[device] = {}, tag
        for scene, metrics in r.median.items():
            row = []
            for m in (m for m in metrics if m not in COUNTED):
                values = [run.metrics[scene][m] for run in r.runs]
                if math.inf in values:
                    raise Unusable(f'{tag}: {scene} gave up waiting in {values.count(math.inf)} runs')
                s = max(spread(values), between(groups, lambda run: run.metrics[scene][m]))
                # Rounded up, so that rounding never makes the measured noise a regression.
                tables[device].setdefault(scene, {})[m] = math.ceil(s * 100) / 100
                row.append(f'{m} {metrics[m]:.1f}, {min(values):.1f} to {max(values):.1f}, {s:.2f}')
            print(f'  {scene:20} ' + ' | '.join(row))
    write_noise(bench / 'noise.toml', tables, tags, old.get('preliminary', []))
    return 0


def write_noise(path, tables, tags, preliminary):
    lines = [f'# Written by `tools/compare.py noise`. How far two medians of {ENOUGH} of one build, or two sessions, are apart, 99th percentile.']
    if preliminary:
        lines += ['# No control has passed there yet (bench/README.md): a regression only warns.', f'preliminary = {json.dumps(preliminary)}']
    lines += ['', '[tags]', *(f'{d} = "{t}"' for d, t in tags.items())]
    for device, scenes in tables.items():
        for scene, metrics in scenes.items():
            lines += ['', f'[{device}."{scene}"]', *(f'{m} = {v:g}' for m, v in metrics.items())]
    path.write_text('\n'.join(lines) + '\n')


# ---- CI ---------------------------------------------------------------------------------------------------------------


def git(root, *args):
    r = subprocess.run(['git', *args], cwd=root, capture_output=True, text=True)
    if r.returncode:
        raise Unusable(f'git {" ".join(args)}: {r.stderr.strip()}')
    return r.stdout


def watched(path, globs):
    """`path` from the repository's root; globs from gallery-android. `**` is any depth."""
    prefix = 'gallery-android/'
    return path.startswith(prefix) and any(fnmatch.fnmatchcase(path[len(prefix):], g.replace('**', '*')) for g in globs)


def sources_digest(root, ref, globs):
    """What the watched files hold. Unlike a commit id it survives a rebase."""
    h = hashlib.sha256()
    for line in git(root, 'ls-tree', '-r', '-z', ref, '--', 'gallery-android').split('\0'):
        if line and watched(line.split('\t', 1)[1], globs):
            h.update(line.encode() + b'\0')
    return h.hexdigest()[:16]


def covered_globs(*configs):
    return list(dict.fromkeys(g for c in configs for entry in c.get('ci', {}).get('covered', []) for g in entry['paths']))


def ci(bench, base, head='HEAD'):
    root = pathlib.Path(git(bench, 'rev-parse', '--show-toplevel').strip())
    budgets = load_toml(bench / 'budgets.toml')
    noise = load_toml(bench / 'noise.toml') if (bench / 'noise.toml').exists() else {}
    fork = git(root, 'merge-base', base, head).strip()
    before = base_budgets(root, fork, bench)
    entries = budgets['ci']['covered'] + before.get('ci', {}).get('covered', [])
    for entry in entries:
        if not entry['scenes']:
            raise Unusable(f'budgets.toml: {", ".join(entry["paths"])} is covered by no scene')
    # What the base covers stays covered: a branch does not take its own paths off the list.
    globs = covered_globs(budgets, before)
    changed = [p for p in git(root, 'diff', '--name-only', '-z', fork, head).split('\0') if p]
    touched = [p for p in changed if watched(p, globs)]
    if not touched:
        print('No code that a benchmark scene covers changed: no results needed.')
        return 0
    results = bench.resolve().relative_to(root.resolve()) / 'results'
    tags = {pathlib.PurePath(p).relative_to(results).parts[0] for p in changed if p.startswith(f'{results}/') and p.endswith('.jsonl')}
    tags = {t for t in tags if (bench / 'results' / t).is_dir()}
    print('Changed:', *touched[:8], *(['and more'] if len(touched) > 8 else []), sep='\n  ')

    verdict = Verdict()
    baseline = base_baseline(root, fork, bench, before)
    if baseline:
        edited = [p for p in changed if p.startswith(f'{results}/{baseline}/')]
        if edited:
            verdict.fail('', '', f'the baseline {baseline} was edited: {edited[0]}')
    else:
        baseline = budgets['gate']['baseline']
    old = read_tag(bench / 'results', baseline)[0]

    current = {}
    for tag in sorted(tags):
        found, broken = read_tag(bench / 'results', tag)
        why = unfit(found, Sources(root, head, globs))
        if why:
            print(f'{tag} does not count: {why}')
        else:
            current[tag] = found
            for b in broken:
                verdict.fail('', '', b)
    if not current:
        verdict.fail('', '', 'no committed results of the code as it is now, from both devices. '
                     'Run tools/bench.py on each after the last change and commit the results.')
    for tag, found in current.items():
        print(f'\n{tag} against {baseline}')
        table(found, old, noise, budgets)
        judge(found, old, budgets, noise, verdict)
        for entry in entries:
            hit = next((p for p in touched if watched(p, entry['paths'])), None)
            for device, scene in itertools.product(found, entry['scenes'] if hit else []):
                if scene not in found[device].median and not skipped_on(found, device, scene):
                    verdict.fail(device, scene, f'missing, and it covers {hit.removeprefix("gallery-android/")}')
    return show(verdict)


def skipped_on(found, device, scene):
    """Whether the bench leaves the scene out on this device (a tablet has nothing to scroll) while another plays it.
    Left out everywhere, the bench does not have the scene yet: that is missing."""
    planned = found[device].planned
    return planned is not None and scene not in planned and any(
        d != device and r.planned is not None and scene in r.planned for d, r in found.items())


class Sources:
    """The covered code at `head`, and whether a run measured the same."""

    def __init__(self, root, head, globs):
        self.root, self.globs = root, globs
        self.digest = sources_digest(root, head, globs)
        self.of_commit = {}

    def same(self, device):
        # A digest also depends on the list of paths. A run from before the list changed still names its commit.
        return device.get('sources') == self.digest or self._at(device.get('commit')) == self.digest

    def _at(self, commit):
        if commit and commit not in self.of_commit:
            try:
                self.of_commit[commit] = sources_digest(self.root, commit, self.globs)
            except Unusable:
                self.of_commit[commit] = None
        return self.of_commit.get(commit)


def unfit(found, sources):
    runs = [r for results in found.values() for r in results.runs]
    # A device that runs elsewhere may be handed the very APK another was built for.
    ours = {r.device.get('apk') for r in runs if r.device.get('built') and not r.device.get('dirty') and sources.same(r.device)}
    for r in runs:
        d = r.device
        if not sources.same(d):
            return f'{r.name} measured other sources'
        if d.get('dirty'):
            return f'{r.name} measured uncommitted changes'
        if not d.get('built') and (d.get('apk') is None or d['apk'] not in ours):
            return f'{r.name} measured an APK built elsewhere'
        if d.get('extras') or d.get('only'):
            return f'{r.name} was not a plain run'
    return None


def base_budgets(root, fork, bench):
    path = bench.resolve().relative_to(root.resolve()) / 'budgets.toml'
    try:
        return tomllib.loads(git(root, 'show', f'{fork}:{path}'))
    except Unusable:
        return {}


def base_baseline(root, fork, bench, before):
    """The baseline of the base: a branch may propose a new one, but is held to the old."""
    if not before:
        return None
    name = before['gate']['baseline']
    try:
        git(root, 'cat-file', '-e', f'{fork}:{bench.resolve().relative_to(root.resolve())}/results/{name}')
        return name
    except Unusable:
        return None


def main(argv):
    p = argparse.ArgumentParser(prog='compare.py', description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('--bench', type=pathlib.Path, default=BENCH, help=argparse.SUPPRESS)
    sub = p.add_subparsers(dest='command', required=True)
    c = sub.add_parser('check')
    c.add_argument('tag')
    c.add_argument('--baseline')
    c.add_argument('--only', choices=CLASSES, help='one device; the gate always takes both')
    c = sub.add_parser('noise')
    c.add_argument('tag')
    c.add_argument('--only', choices=CLASSES, help='measure one device again and keep the other')
    c = sub.add_parser('ci')
    c.add_argument('--base', required=True)
    c.add_argument('--head', default='HEAD')
    a = p.parse_args(argv)
    try:
        if a.command == 'check':
            return check(a.bench, a.tag, a.baseline, (a.only,) if a.only else CLASSES)
        if a.command == 'noise':
            return noise_command(a.bench, a.tag, (a.only,) if a.only else CLASSES)
        return ci(a.bench, a.base, a.head)
    except Unusable as e:
        print(e, file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
