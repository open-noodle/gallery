"""Runs as tools/bench.py writes them, small enough to read."""
import json
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).parents[1]))

DEVICES = {'sm-a526u1': 'phone', '25099rp13g': 'tablet'}
SCENES = {'fling days': 'grid', 'open and back': 'transition'}


def scene(name, kind, number, counted=False, **over):
    s = {
        'type': 'scene', 'name': name, 'kind': kind, 'pass': number, 'counted': counted, 'ms': 5000, 'ticks': 600,
        'fps': 120.0, 'gap': 17.0, 'frames': 500, 'dropped': 0, 'over33': 0, 'over100': 0, 'stalls': [], 'gc': 0, 'cpu': 1.0,
        'total': [9.0, 12.0, 20.0], 'wait': [0.5, 1.0, 9.0], 'ui': [0.7, 2.0, 5.0], 'sync': [0.1, 0.1, 0.2],
        'issue': [1.5, 3.0, 8.0], 'swap': [1.0, 2.0, 5.0], 'gpu': [6.0, 8.0, 12.0],
    }
    if counted:
        s['drawing'] = {'frames': 400, 'objects': 0, 'bytes': 0, 'worst': 0}
    s.update(over)
    return s


def run(slug='sm-a526u1', scenes=SCENES, change=None, pss=500, **device):
    """One complete run. `change(scene)` edits each scene record."""
    out = [{
        'type': 'device', 'v': 1, 'class': DEVICES[slug], 'model': slug, 'fingerprint': 'f', 'sources': 'digest', 'dirty': False,
        'built': True, 'extras': {}, 'only': '', **device,
    }]
    out.append({'type': 'start', 'passes': 2, 'counting': True, 'only': '', 'scenes': list(scenes), 'facts': {
        'class': DEVICES[slug], 'window': '1080x2400', 'hz': '120', 'variant': 'none', 'debuggable': 'false'}})
    for number in (1, 2, 3):
        for name, kind in scenes.items():
            s = scene(name, kind, number, counted=number == 3)
            if change:
                change(s)
            out.append(s)
        if number < 3:
            out.append({'type': 'wait', 'name': 'screen full', 'pass': number, 'ms': 900, 'timedOut': False})
    out.append({'type': 'end', 'scenes': 3 * len(scenes)})
    for k, r in enumerate(out[1:]):
        r.update(run='r', seq=k)
    out.append({'type': 'meminfo', 'pssMb': pss, 'bitmapsMb': 0})
    out.append({'type': 'thermal', 'status': 0})
    out.append({'type': 'result', 'ok': True})
    return out


def write(root, tag, slug, runs):
    d = pathlib.Path(root) / tag / slug
    d.mkdir(parents=True, exist_ok=True)
    for k, records in enumerate(runs, 1):
        (d / f'run-{k}.jsonl').write_text(''.join(json.dumps(r) + '\n' for r in records))


def both(root, tag, n=3, **kw):
    for slug in DEVICES:
        write(root, tag, slug, [run(slug, **kw) for _ in range(n)])
