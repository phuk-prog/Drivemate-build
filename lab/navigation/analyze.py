#!/usr/bin/env python3
"""analyze.py RESULTS_DIR [OUT.md]: compare the engines' results (RESULTS_DIR/<engine>.json) and write a report.

Only derived metrics are written. Route shapes are read to measure how closely engines follow the same roads
and are never copied into the report. 'consensus' is the median of the other engines on the same pair."""
import collections
import json
import math
import statistics as st
import sys
from pathlib import Path

LAT0 = 53.4
KX, KY = 111320 * math.cos(math.radians(LAT0)), 110540
CELL, STEP = 30.0, 20.0


def load(directory):
    out = {}
    for f in sorted(Path(directory).glob('*.json')):
        if f.name == 'pairs.json':
            continue
        d = json.loads(f.read_text(encoding='utf-8'))
        if 'rows' in d:
            out[d['engine']] = {'version': d.get('version', ''), 'rows': {r['id']: r for r in d['rows']}}
    return out


def pct(v, p):
    v = sorted(v)
    return v[min(len(v) - 1, int(round(p / 100 * (len(v) - 1))))] if v else float('nan')


def resample(geometry):
    pts = [(lon * KX, lat * KY) for lat, lon in geometry]
    out, carry = [], 0.0
    for (x0, y0), (x1, y1) in zip(pts, pts[1:]):
        seg = math.hypot(x1 - x0, y1 - y0)
        d = STEP - carry
        while d <= seg:
            t = d / seg if seg else 0
            out.append((x0 + (x1 - x0) * t, y0 + (y1 - y0) * t))
            d += STEP
        carry = (carry + seg) % STEP if seg < STEP else seg - (d - STEP)
    return out or pts[:1]


def cells(points):
    return {(int(x // CELL), int(y // CELL)) for x, y in points}


def covered(points, other_cells):
    hit = 0
    for x, y in points:
        cx, cy = int(x // CELL), int(y // CELL)
        if any((cx + i, cy + j) in other_cells for i in (-1, 0, 1) for j in (-1, 0, 1)):
            hit += 1
    return hit / len(points) if points else 0.0


def similarity(a, b):
    pa, pb = resample(a), resample(b)
    return (covered(pa, cells(pb)) + covered(pb, cells(pa))) / 2


def heading(a, b):
    return math.degrees(math.atan2(b[0] - a[0], b[1] - a[1]))


def wrap(deg):
    return (deg + 180) % 360 - 180


def geo_turns(geometry):
    """Turns found from the route shape alone, the same way for every engine: heading change over about 60 m."""
    pts = resample(geometry)
    if len(pts) < 6:
        return {'left': 0, 'right': 0, 'uturn': 0}
    heads = [heading(a, b) for a, b in zip(pts, pts[1:])]
    delta = [wrap(b - a) for a, b in zip(heads, heads[1:])]
    out = {'left': 0, 'right': 0, 'uturn': 0}
    k = 0
    while k < len(delta) - 2:
        s = sum(delta[k:k + 3])
        if abs(s) >= 40:
            if abs(s) >= 150:
                out['uturn'] += 1
            else:
                out['left' if s < 0 else 'right'] += 1
            k += 3
        else:
            k += 1
    return out


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('--')]
    only = next((a.split('=', 1)[1] for a in sys.argv if a.startswith('--set=')), None)
    sys.argv_all = list(sys.argv)
    sys.argv = [sys.argv[0]] + args
    data = load(sys.argv[1])
    engines = list(data)
    ids = sorted(set.intersection(*[set(d['rows']) for d in data.values()]))
    if only:
        ids = [i for i in ids if data[engines[0]]['rows'][i]['set'] == only]
    pairs_file = Path(sys.argv[1]) / 'pairs.json'
    pairs = ({p['id']: p for p in json.loads(pairs_file.read_text(encoding='utf-8'))}
             if pairs_file.exists() else {})
    box = next((a.split('=', 1)[1] for a in sys.argv_all if a.startswith('--bbox=')), None)
    if box:  # keep pairs whose start and end both lie inside W,S,E,N (the area DriveMate's pack covers)
        w, s, e_, n = map(float, box.split(','))
        inside = lambda q: s <= q[0] <= n and w <= q[1] <= e_
        ids = [i for i in ids if inside(pairs[i]['o']) and inside(pairs[i]['d'])]
    both = [i for i in ids if all(data[e]['rows'][i]['ok'] for e in engines)]
    instr = [e for e in engines if all('steps' in data[e]['rows'][i] for i in both)]
    lines = ['# Navigation engine comparison: baseline', '',
             'Map data: OpenStreetMap, (c) OpenStreetMap contributors, Greater Manchester extract (Geofabrik), identical '
             f'for every engine. Pairs analysed: {len(ids)} (from the fixed pairs file; filters: '
             f'{" ".join(a for a in sys.argv_all if a.startswith("--")) or "none"}). Derived metrics only. '
             'See LEGAL.md.', '',
             f'Routes every engine could answer: {len(both)} of {len(ids)}.', '']
    lines += ['## Reliability and speed', '', '| Engine | Version | Routed | Failed | Query ms p50 | p95 |', '|---|---|---:|---:|---:|---:|']
    for e in engines:
        rows = [data[e]['rows'][i] for i in ids]
        ok = [r for r in rows if r['ok']]
        ms = [r['ms'] for r in ok]
        lines.append(f"| {e} | {data[e]['version'] or '-'} | {len(ok)} | {len(rows) - len(ok)} | "
                     f"{pct(ms, 50):.1f} | {pct(ms, 95):.1f} |")
    errs = {e: collections.Counter(data[e]['rows'][i]['error'] for i in ids if not data[e]['rows'][i]['ok'])
            for e in engines}
    for e, c in errs.items():
        if c:
            lines.append(f'\n{e} errors: ' + ', '.join(f'{k} x{v}' for k, v in c.most_common(3)))
    lines += ['', '## Journey (routes all engines answered)', '',
              '| Engine | Median km | Median min | Mean speed km/h | Duration vs consensus | Distance vs consensus |',
              '|---|---:|---:|---:|---:|---:|']
    for e in engines:
        rs = [data[e]['rows'][i] for i in both]
        dur_ratio, dist_ratio = [], []
        for i in both:
            others = [data[o]['rows'][i] for o in engines if o != e]
            dur_ratio.append(data[e]['rows'][i]['duration_s'] / st.median(x['duration_s'] for x in others))
            dist_ratio.append(data[e]['rows'][i]['distance_m'] / st.median(x['distance_m'] for x in others))
        speed = [r['distance_m'] / r['duration_s'] * 3.6 for r in rs if r['duration_s']]
        lines.append(f"| {e} | {st.median(r['distance_m'] for r in rs) / 1000:.1f} | "
                     f"{st.median(r['duration_s'] for r in rs) / 60:.1f} | {st.median(speed):.1f} | "
                     f"{st.median(dur_ratio):.3f} | {st.median(dist_ratio):.3f} |")
    real = [i for i in both if 'actual_s' in pairs.get(i, {})]
    if real:
        lines += ['', f'## Travel time against real drives ({len(real)} recorded drives)', '',
                  'Signed error = (engine - real) / real, using the real elapsed time of the whole drive. '
                  'Negative means the engine is too optimistic.', '',
                  '| Engine | Median signed error | Mean absolute error | Worst absolute error |', '|---|---:|---:|---:|']
        for e in engines:
            err = [(data[e]['rows'][i]['duration_s'] - pairs[i]['actual_s']) / pairs[i]['actual_s'] for i in real]
            lines.append(f"| {e} | {st.median(err):+.1%} | {st.mean(abs(x) for x in err):.1%} | "
                         f"{max(abs(x) for x in err):.1%} |")
    lines += ['', 'Ratios above 1 mean slower or longer than the other engines on the same trip.', '',
              '## Turns found from the route shape (same method for every engine), per 10 km', '',
              '| Engine | Lefts | Rights | U-turns |', '|---|---:|---:|---:|']
    for e in engines:
        rs = [data[e]['rows'][i] for i in both]
        km = sum(r['distance_m'] for r in rs) / 10000
        t = [geo_turns(r['geometry']) for r in rs]
        lines.append(f"| {e} | {sum(x['left'] for x in t) / km:.1f} | {sum(x['right'] for x in t) / km:.1f} | "
                     f"{sum(x['uturn'] for x in t) / km:.2f} |")
    lines += ['', '## Instructions per 10 km (engines that report an instruction list)', '',
              '| Engine | Steps | Lefts | Rights | Straight | U-turns | Roundabouts | Ramps |', '|---|---:|---:|---:|---:|---:|---:|---:|']
    for e in instr:
        rs = [data[e]['rows'][i] for i in both]
        km = sum(r['distance_m'] for r in rs) / 10000
        cell = lambda k: f"{sum(r[k] for r in rs) / km:.1f}"
        lines.append(f"| {e} | {cell('steps')} | {cell('left')} | {cell('right')} | {cell('straight')} | "
                     f"{cell('uturn')} | {cell('roundabouts')} | {cell('ramps')} |")
    lines += ['', '## Instruction detail (share of steps)', '',
              '| Engine | Has street name | Has instruction text | Steps with lane data | Roundabouts with exit number |',
              '|---|---:|---:|---:|---:|']
    for e in instr:
        rs = [data[e]['rows'][i] for i in both]
        steps = sum(r['steps'] for r in rs) or 1
        rb = sum(r['roundabouts'] for r in rs) or 1
        lines.append(f"| {e} | {sum(r['named_steps'] for r in rs) / steps:.0%} | "
                     f"{sum(r['text_steps'] for r in rs) / steps:.0%} | {sum(r['lane_steps'] for r in rs) / steps:.1%} | "
                     f"{sum(r['exit_numbers'] for r in rs) / rb:.0%} |")
    lines += ['', '## How closely engines follow the same roads', '',
              'Share of each route within about 45 m of the other engine\'s route (both directions averaged).', '',
              '| Pair | Median | Routes below 90% |', '|---|---:|---:|']
    sims = collections.defaultdict(dict)
    for a in range(len(engines)):
        for b in range(a + 1, len(engines)):
            ea, eb = engines[a], engines[b]
            vals = {i: similarity(data[ea]['rows'][i]['geometry'], data[eb]['rows'][i]['geometry']) for i in both}
            sims[(ea, eb)] = vals
            lines.append(f"| {ea} vs {eb} | {st.median(vals.values()):.1%} | {sum(v < 0.9 for v in vals.values())} |")
    lines += ['', '## Where the engines disagree most (candidates for review)', '',
              '| Pair id | Crow m | Slowest engine | Fastest engine | Spread | Lowest road overlap |', '|---|---:|---|---|---:|---:|']
    spread = []
    for i in both:
        d = {e: data[e]['rows'][i]['duration_s'] for e in engines}
        lo = min(d, key=d.get)
        hi = max(d, key=d.get)
        low_sim = min(v[i] for v in sims.values()) if sims else 1.0
        spread.append((d[hi] / d[lo], i, hi, lo, low_sim))
    for ratio, i, hi, lo, low_sim in sorted(spread, reverse=True)[:12]:
        lines.append(f"| {i} | {data[hi]['rows'][i]['crow_m']} | {hi} | {lo} | x{ratio:.2f} | {low_sim:.0%} |")
    bands = collections.defaultdict(list)
    for i in both:
        bands[data[engines[0]]['rows'][i]['band']].append(i)
    lines += ['', '## Median minutes by trip length', '', '| Engine | ' + ' | '.join(sorted(bands)) + ' |',
              '|---|' + '---:|' * len(bands)]
    for e in engines:
        lines.append(f'| {e} | ' + ' | '.join(
            f"{st.median(data[e]['rows'][i]['duration_s'] for i in bands[b]) / 60:.1f}" for b in sorted(bands)) + ' |')
    text = '\n'.join(lines) + '\n'
    if len(sys.argv) > 2:
        Path(sys.argv[2]).write_text(text, encoding='utf-8')
    print(text)


if __name__ == '__main__':
    main()
