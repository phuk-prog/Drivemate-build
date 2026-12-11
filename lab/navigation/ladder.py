#!/usr/bin/env python3
"""The navigation ladder: small, exact route checks that grow in area only when DriveMate scores 100%.

  ladder.py pairs CLIP.osm.pbf RUNG > pairs.json          (needs osmium-tool)
  ladder.py score RESULTS_DIR RUNG [--md OUT.md] [--json OUT.json]

Every engine routes the same pairs on the same OpenStreetMap snapshot. For each pair the 'expected' route is the
one the reference engines (OSRM, Valhalla, GraphHopper) agree on; every engine, DriveMate included, is checked
against the engines other than itself, so the references are rated by the same rules. A rung is passed when
DriveMate passes every check on every pair. Only derived numbers and positions are written (see LEGAL.md).
"""
import argparse
import json
import math
import random
import statistics as st
import subprocess
import sys
import tempfile
from pathlib import Path

SEED = 20261211
REFERENCES = ('osrm', 'valhalla', 'graphhopper')
# Rungs grow outwards from Stockport town centre and stay inside the DriveMate pack (-2.245,53.365,-2.135,53.425).
# box = south, west, north, east.
RUNGS = {
    1: {'box': (53.4040, -2.1660, 53.4130, -2.1510), 'pairs': 10, 'crow': (300, 1000)},     # about 1 x 1 km
    2: {'box': (53.3995, -2.1735, 53.4175, -2.1435), 'pairs': 20, 'crow': (500, 2000)},     # about 2 x 2 km
    3: {'box': (53.3860, -2.1950, 53.4220, -2.1400), 'pairs': 30, 'crow': (1000, 4000)},    # about 4 x 3.7 km
    4: {'box': (53.3680, -2.2420, 53.4220, -2.1380), 'pairs': 50, 'crow': (2000, 7000)},    # the whole pack
    # Baseline for the Navigation Excellence standard (11 Dec 2026, RTE-01: at least 1,000 distinct scenarios).
    # Not a ladder step: it measures where DriveMate stands. Alternate pairs are 'development' (may be studied
    # and used for fixes) and 'validation' (held back: never tune against them).
    5: {'box': (53.3680, -2.2420, 53.4220, -2.1380), 'pairs': 1000, 'crow': (300, 9000), 'split': True},
}
# Standard targets reported for the baseline (RTE-01, spec 17): local route (up to 10 miles) P95 <= 500 ms.
# Measured on the CI machine's JVM, not a phone: diagnostic only until repeated on the reference phone (spec 7).
LOCAL_P95_MS = 500.0
# Start and end points: interior vertices (not junctions) of ordinary drivable roads, so there is exactly one road
# to snap to. Motorways and slip roads are left out as start or end points (they can still be driven on).
POINT_HIGHWAYS = ('trunk', 'primary', 'secondary', 'tertiary', 'unclassified', 'residential', 'living_street')
FILTER = ('motorway,motorway_link,trunk,trunk_link,primary,primary_link,secondary,secondary_link,'
          'tertiary,tertiary_link,unclassified,residential,living_street')

# Check limits. Each is a plain number so a failure says exactly how far off it was.
END_M = 25.0          # route must start / end within this of the requested point
SAME_ROAD = 0.90      # share of the route that lies on the expected roads (both directions averaged)
ROAD_TOL_M = 12.0     # a resampled point is 'on' the other route within this distance
LEN_PCT, LEN_M = 5.0, 30.0    # length within +-5 % (or 30 m) of the expected route
REF_PCT = 5.0         # a route is as good as the agreed one when the neutral free-flow model times it within +5 %
ALT_PCT = 10.0        # a route identical to another legal, clean engine's route is accepted up to +10 % length
TIME_PCT, TIME_S = 20.0, 30.0  # travel time within +-20 % (or 30 s) of the median of the other engines
TIME_COUNTS = False   # travel time is reported but does not decide pass/fail: no validated reference exists yet (needs real drives)
MAX_MS = 1000.0       # warm routing time
STEP = 5.0

LAT0 = 53.4
KX, KY = 111320 * math.cos(math.radians(LAT0)), 110540


# ---------------------------------------------------------------- geometry

def xy(p):
    return p[1] * KX, p[0] * KY


def latlon(x, y):
    return [round(y / KY, 6), round(x / KX, 6)]


def dist(a, b):
    (x0, y0), (x1, y1) = xy(a), xy(b)
    return math.hypot(x1 - x0, y1 - y0)


def resample(geometry, step=STEP):
    pts = [xy(p) for p in geometry]
    if len(pts) < 2:
        return pts
    out = [pts[0]]
    carry = 0.0
    for (x0, y0), (x1, y1) in zip(pts, pts[1:]):
        seg = math.hypot(x1 - x0, y1 - y0)
        d = step - carry
        while d <= seg:
            t = d / seg
            out.append((x0 + (x1 - x0) * t, y0 + (y1 - y0) * t))
            d += step
        carry = seg - (d - step)
    out.append(pts[-1])
    return out


class SegIndex:
    """Segments of a polyline in a 25 m grid, for fast 'distance to route' queries."""
    CELL = 25.0

    def __init__(self, geometry):
        self.grid = {}
        pts = [xy(p) for p in geometry]
        for a, b in zip(pts, pts[1:]):
            x0, x1 = sorted((a[0], b[0]))
            y0, y1 = sorted((a[1], b[1]))
            for i in range(int(x0 // self.CELL) - 1, int(x1 // self.CELL) + 2):
                for j in range(int(y0 // self.CELL) - 1, int(y1 // self.CELL) + 2):
                    self.grid.setdefault((i, j), []).append((a, b))

    def near(self, p, tol):
        cell = (int(p[0] // self.CELL), int(p[1] // self.CELL))
        for a, b in self.grid.get(cell, ()):
            if seg_dist(p, a, b) <= tol:
                return True
        return False


def seg_dist(p, a, b):
    dx, dy = b[0] - a[0], b[1] - a[1]
    L = dx * dx + dy * dy
    t = 0.0 if L == 0 else max(0.0, min(1.0, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / L))
    return math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy)


def on_share(a, b):
    """Share of route a lying on route b, and the longest stretch of a off b (metres, start position)."""
    pa, idx = resample(a), SegIndex(b)
    flags = [idx.near(p, ROAD_TOL_M) for p in pa]
    best, run, start, best_start = 0, 0, None, None
    for k, f in enumerate(flags):
        if f:
            run = 0
            continue
        if run == 0:
            start = k
        run += 1
        if run > best:
            best, best_start = run, start
    off = {'m': round(best * STEP), 'at': latlon(*pa[best_start]) if best_start is not None else None}
    return (sum(flags) / len(flags) if flags else 0.0), off


def similarity(a, b):
    s1, off = on_share(a, b)
    s2, _ = on_share(b, a)
    return (s1 + s2) / 2, off


def uturns(geometry):
    """Heading reversals of 150 degrees or more within about 30 m: a U-turn or a there-and-back spur."""
    pts = resample(geometry)
    if len(pts) < 8:
        return 0
    heads = [math.degrees(math.atan2(y1 - y0, x1 - x0)) for (x0, y0), (x1, y1) in zip(pts, pts[1:])]
    n, k = 0, 0
    while k < len(heads) - 6:
        d = abs((heads[k + 6] - heads[k] + 180) % 360 - 180)
        if d >= 150:
            n += 1
            k += 6
        else:
            k += 1
    return n


# ---------------------------------------------------------------- pairs

CAR_DENY = {'no', 'private', 'agricultural', 'forestry', 'delivery', 'customers', 'permit', 'emergency', 'military',
            'discouraged'}
CAR_ALLOW = {'yes', 'permissive', 'destination', 'designated'}


def car_can_use(tags):
    """Roughly the pack builder's rule: the most specific access tag wins; unknown values and conditional bans exclude."""
    if tags.get('area') == 'yes':
        return False
    ok = True
    for key in ('access', 'vehicle', 'motor_vehicle', 'motorcar'):
        v = tags.get(key)
        if v is None:
            continue
        if v in CAR_DENY:
            ok = False
        elif v in CAR_ALLOW:
            ok = True
        else:
            return False
    return ok and not any(k.endswith(':conditional') and k.split(':')[0] in ('access', 'vehicle', 'motor_vehicle',
                                                                              'motorcar', 'oneway') for k in tags)


def largest_car_network(ways):
    """Coordinates on the biggest set of car-usable ways that touch each other (a closed pocket is left out)."""
    parent = {}

    def find(x):
        while parent.setdefault(x, x) != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x
    for tags, coords in ways:
        if tags.get('highway') and car_can_use(tags):
            for c in coords[1:]:
                parent[find(c)] = find(coords[0])
    size = {}
    for c in list(parent):
        size[find(c)] = size.get(find(c), 0) + 1
    if not size:
        return set()
    root = max(size, key=size.get)
    return {c for c in parent if find(c) == root}


def road_points(pbf, box):
    s, w, n, e = box
    with tempfile.TemporaryDirectory() as tmp:
        roads, seq = Path(tmp, 'roads.pbf'), Path(tmp, 'roads.geojsonseq')
        subprocess.run(['osmium', 'tags-filter', str(pbf), f'w/highway={FILTER}', '-o', str(roads), '--overwrite'],
                       check=True, capture_output=True)
        subprocess.run(['osmium', 'export', str(roads), '-f', 'geojsonseq', '-o', str(seq), '--overwrite'],
                       check=True, capture_output=True)
        ways = []
        for line in seq.read_text(encoding='utf-8').splitlines():
            line = line.strip('\x1e \t')
            if not line:
                continue
            f = json.loads(line)
            g = f.get('geometry') or {}
            if g.get('type') == 'LineString':
                ways.append((f.get('properties', {}),
                             [(round(lat, 6), round(lon, 6)) for lon, lat in g['coordinates']]))
    network = largest_car_network(ways)
    use = {}
    for _, coords in ways:
        for k, c in enumerate(coords):
            use[c] = use.get(c, 0) + (2 if k in (0, len(coords) - 1) else 1)
    out, unreachable = set(), set()
    for tags, coords in ways:
        if tags.get('highway', '') not in POINT_HIGHWAYS:
            continue
        for c in coords[1:-1]:
            if use[c] == 1 and s <= c[0] <= n and w <= c[1] <= e:
                out.add(c)
                if c not in network:
                    unreachable.add(c)
    return sorted(out), unreachable


def make_pairs(pts, rung, unreachable=()):
    spec = RUNGS[rung]
    lo, hi = spec['crow']
    rng = random.Random(SEED + rung)
    out, seen, tries = [], set(), 0
    while len(out) < spec['pairs'] and tries < 500000:
        tries += 1
        a, b = rng.choice(pts), rng.choice(pts)
        d = dist(a, b)
        # A point cars cannot get to (inside a pocket closed to motor vehicles) cannot be served by any engine:
        # the draw is skipped, the random sequence goes on, so pairs that were reachable keep their coordinates.
        if a in unreachable or b in unreachable:
            continue
        if lo <= d < hi and (a, b) not in seen:
            seen.add((a, b))
            # set 'pack' so DriveMate's lab runner (NavLabRunnerTest) routes them.
            pair = {'id': f'rung{rung}-{len(out):02d}', 'set': 'pack', 'band': f'rung{rung}',
                    'o': list(a), 'd': list(b), 'crow_m': round(d)}
            if spec.get('split'):
                pair['split'] = 'validation' if len(out) % 2 else 'development'
            out.append(pair)
    if len(out) < spec['pairs']:
        raise SystemExit(f'rung {rung}: only {len(out)} pairs')
    return out


# ---------------------------------------------------------------- scoring

def load(directory):
    out = {}
    for f in sorted(Path(directory).rglob('*.json')):
        try:
            d = json.loads(f.read_text(encoding='utf-8'))
        except (ValueError, UnicodeDecodeError):
            continue
        if isinstance(d, dict) and 'engine' in d and isinstance(d.get('rows'), list) and 'faults' not in d:
            out[d['engine']] = {'version': d.get('version', ''), 'rows': {r['id']: r for r in d['rows']},
                                'cold_ms': d.get('cold_ms')}
    return out


def expected_for(pair_id, data, engine, rules=None, quality=None):
    """The legal route the reference engines other than `engine` agree on, or None with the reason.

    `rules` is diagnose.py's {engine: {pair: [rule breaks]}}; a route that breaks a rule is never 'expected'."""
    rules = rules or {}
    routed = [e for e in REFERENCES if e != engine and e in data
              and data[e]['rows'].get(pair_id, {}).get('ok') and len(data[e]['rows'][pair_id].get('geometry') or []) > 1]
    refs = [e for e in routed if not rules.get(e, {}).get(pair_id)]
    # The expected route must also meet the quality checks every engine is held to (no service-road shortcut, no
    # U-turn), unless none of the legal routes does.
    quality = quality or {}
    clean = [e for e in refs if (quality.get(e, {}).get(pair_id) or {}).get('service_m', 0) <= 30
             and (quality.get(e, {}).get(pair_id) or {}).get('uturns', 0) == 0]
    if clean:
        refs = clean
    if len(refs) == 1:
        return refs[0], refs, ''  # the only legal route among the others
    if len(refs) < 2:
        return None, refs, ('the other engines\' routes all break a rule' if routed else
                            'fewer than two other engines routed it')
    sim = {}
    for i, a in enumerate(refs):
        for b in refs[i + 1:]:
            s, _ = similarity(data[a]['rows'][pair_id]['geometry'], data[b]['rows'][pair_id]['geometry'])
            sim[a, b] = sim[b, a] = s
    agree = [e for e in refs if any(sim[e, o] >= SAME_ROAD for o in refs if o != e)]
    if not agree:
        return None, refs, 'the other engines disagree with each other'
    best = max(agree, key=lambda e: (sum(sim[e, o] for o in agree if o != e),
                                     -data[e]['rows'][pair_id]['distance_m']))
    return best, refs, ''


def check(pair, engine, data, rules=None, quality=None):
    pid = pair['id']
    row = data[engine]['rows'].get(pid)
    res = {'engine': engine, 'pair': pid, 'fails': [], 'values': {}}
    if not row or not row.get('ok') or len(row.get('geometry') or []) < 2:
        res['fails'].append(f"no route ({(row or {}).get('error', 'not asked')})")
        return res
    rules, quality = rules or {}, quality or {}
    g = row['geometry']
    v = res['values']
    v['start_m'], v['end_m'] = round(dist(g[0], pair['o']), 1), round(dist(g[-1], pair['d']), 1)
    if v['start_m'] > END_M:
        res['fails'].append(f"starts {v['start_m']} m from the start point (limit {END_M:g})")
    if v['end_m'] > END_M:
        res['fails'].append(f"ends {v['end_m']} m from the destination (limit {END_M:g})")
    v['ms'] = row.get('ms')
    if v['ms'] is not None and v['ms'] > MAX_MS:
        res['fails'].append(f"took {v['ms']:.0f} ms (limit {MAX_MS:g})")
    breaks = rules.get(engine, {}).get(pid) or []
    if breaks:
        res['fails'].append('breaks a road rule: ' + '; '.join(
            f"{b['kind']} at {b['at']}" + (f" ({b['why']})" if b.get('why') else '')
            + (f" ({b['rule']})" if b.get('rule') else '') + (f" ({b['barrier']})" if b.get('barrier') else '')
            for b in breaks))

    exp, refs, why = expected_for(pid, data, engine, rules, quality)
    agreed = exp is not None and len(refs) >= 2
    others = [e for e in REFERENCES if e != engine and e in data and data[e]['rows'].get(pid, {}).get('ok')]
    if exp is not None:
        s, off = similarity(g, data[exp]['rows'][pid]['geometry'])
        v['expected'], v['same_road'] = exp, round(s, 3)
    else:
        s, off = 0.0, None
    if not agreed:
        res['ambiguous'] = why or 'only one other engine has a legal route'
        legal = [e for e in refs]  # refs are the other engines with a legal route
        best = max(((similarity(g, data[e]['rows'][pid]['geometry'])[0], e) for e in legal), default=(0.0, None))
        shortest = min((data[e]['rows'][pid]['distance_m'] for e in legal), default=None)
        v['same_road'] = round(best[0], 3) if legal else None
        if legal and best[0] < SAME_ROAD and not breaks \
                and row['distance_m'] > shortest + max(LEN_PCT / 100 * shortest, LEN_M):
            res['fails'].append(f"no agreed route; its own route is {row['distance_m']:.0f} m, longer than the "
                                f"shortest legal other ({shortest:.0f} m) and matches none of them "
                                f"(best {best[1]} {100 * best[0]:.0f} %)")
        elif legal and best[0] < SAME_ROAD and breaks:
            res['fails'].append(f"matches no legal route of the others (best {best[1]} {100 * best[0]:.0f} %)")
    else:
        er = data[exp]['rows'][pid]
        v['len_ratio'] = round(row['distance_m'] / er['distance_m'], 3) if er['distance_m'] else None
        if s < SAME_ROAD and not breaks:
            # The references split: a route identical to another engine's legal, clean route is a recognised
            # alternative, not a fault, unless it is much longer than the agreed one.
            for e in refs:
                if e == exp:
                    continue
                alt = data[e]['rows'][pid]
                if similarity(g, alt['geometry'])[0] >= SAME_ROAD \
                        and row['distance_m'] <= er['distance_m'] * (1 + ALT_PCT / 100) + LEN_M:
                    v['alternative_of'] = e
                    res['note'] = (f"same route as {e} (legal), {100 * (row['distance_m'] / er['distance_m'] - 1):+.1f} % "
                                   f"vs the {exp} route")
                    return finish_time_and_quality(res, pair, engine, data, rules, quality, exp, g, others, 1.0)
        if s < SAME_ROAD and not breaks:
            # Different roads are fine when the route is just as good: judged by the neutral free-flow model
            # (eta_reference.py, identical for every engine, counts speeds, signals, crossings and turns), not by
            # who happens to agree with whom. Still legal and clean (checked below), and not much longer.
            mine = (quality.get(engine, {}).get(pid) or {}).get('ref_s')
            theirs = (quality.get(exp, {}).get(pid) or {}).get('ref_s')
            if mine and theirs and mine <= theirs * (1 + REF_PCT / 100) \
                    and row['distance_m'] <= er['distance_m'] * (1 + ALT_PCT / 100) + LEN_M:
                v['equal_quality'] = True
                res['note'] = (f"different roads from {exp}, as good by the neutral free-flow model "
                               f"({mine:.0f} s vs {theirs:.0f} s), {100 * (row['distance_m'] / er['distance_m'] - 1):+.1f} % length")
                return finish_time_and_quality(res, pair, engine, data, rules, quality, exp, g, others, 1.0)
        if s < SAME_ROAD:
            res['fails'].append(f"different roads: {100 * s:.0f} % on the expected route (limit {100 * SAME_ROAD:g} %); "
                                f"longest stretch off it {off['m']} m from {off['at']}")
        if abs(row['distance_m'] - er['distance_m']) > max(LEN_PCT / 100 * er['distance_m'], LEN_M):
            res['fails'].append(f"length {row['distance_m']:.0f} m vs {er['distance_m']:.0f} m expected "
                                f"({100 * (row['distance_m'] / er['distance_m'] - 1):+.1f} %, limit +-{LEN_PCT:g} %)")

    return finish_time_and_quality(res, pair, engine, data, rules, quality, exp, g, others, s)


def finish_time_and_quality(res, pair, engine, data, rules, quality, exp, g, others, s):
    pid, v, row = pair['id'], res['values'], data[engine]['rows'][pair['id']]
    # Time: only like for like, against the other engines that drove the same roads.
    same = [e for e in others if similarity(g, data[e]['rows'][pid]['geometry'])[0] >= SAME_ROAD]
    if same:
        med = st.median(data[e]['rows'][pid]['duration_s'] for e in same)
        v['time_ratio'] = round(row['duration_s'] / med, 3) if med else None
        if med and abs(row['duration_s'] - med) > max(TIME_PCT / 100 * med, TIME_S):
            msg = (f"travel time {row['duration_s']:.0f} s vs {med:.0f} s median of the engines on the "
                   f"same roads ({100 * (row['duration_s'] / med - 1):+.0f} %, limit +-{TIME_PCT:g} %)")
            if TIME_COUNTS:
                res['fails'].append(msg)
            else:
                res.setdefault('info', []).append(msg)

    # U-turns and service-road shortcuts, from the roads actually driven (diagnose.py) when available.
    q = quality.get(engine, {}).get(pid)
    qe = quality.get(exp, {}).get(pid) if exp else None
    if q is not None:
        v['uturns'] = q['uturns']
        base = qe['uturns'] if qe else 0
        if q['uturns'] > base:
            res['fails'].append(f"{q['uturns']} U-turn(s) (same road driven back), expected route has {base}")
        v['service_m'] = q['service_m']
        if q['service_m'] > 30 and (qe is None or qe['service_m'] <= 30):
            res['fails'].append(f"uses {q['service_m']} m of service road (car park / access road) as a shortcut; "
                                f"the expected route uses {qe['service_m'] if qe else 0} m")
    elif exp:
        v['uturns'], ue = uturns(g), uturns(data[exp]['rows'][pid]['geometry'])
        if v['uturns'] > ue:
            res['fails'].append(f"{v['uturns']} U-turn(s) or there-and-back spurs, expected route has {ue}")
    return res


def score(directory, rung):
    data = load(directory)
    diag = Path(directory, 'diagnose.json')
    d = json.loads(diag.read_text(encoding='utf-8')) if diag.exists() else {}
    rules, quality = d.get('rules', {}), d.get('quality', {})
    pairs = json.loads(Path(directory, 'pairs.json').read_text(encoding='utf-8')) \
        if Path(directory, 'pairs.json').exists() else None
    if pairs is None:
        found = list(Path(directory).rglob('pairs.json'))
        if not found:
            raise SystemExit('pairs.json not found')
        pairs = json.loads(found[0].read_text(encoding='utf-8'))
    pairs = [p for p in pairs if p.get('band') == f'rung{rung}']
    engines = [e for e in ('drivemate',) + REFERENCES if e in data]
    results = {e: [check(p, e, data, rules, quality) for p in pairs] for e in engines}
    summary = {}
    for e, rows in results.items():
        n = len(rows)
        cat = {'found': 0, 'legal': 0, 'ends': 0, 'roads': 0, 'length': 0, 'time': 0, 'uturns': 0, 'service': 0,
               'speed': 0}
        for r in rows:
            f = ' '.join(r['fails'])
            cat['found'] += 'no route' not in f
            cat['legal'] += 'road rule' not in f and 'no route' not in f
            cat['ends'] += 'starts' not in f and 'ends ' not in f and 'no route' not in f
            cat['roads'] += 'different roads' not in f and 'matches no' not in f and 'no agreed route;' not in f \
                and 'no route' not in f
            cat['length'] += 'length' not in f and 'no route' not in f
            cat['time'] += 'travel time' not in f and not any('travel time' in i for i in r.get('info', [])) \
                and 'average speed' not in f and 'no route' not in f
            cat['service'] += 'service road' not in f and 'no route' not in f
            cat['uturns'] += 'U-turn' not in f and 'no route' not in f
            cat['speed'] += 'took' not in f and 'no route' not in f
        vals = [r['values'] for r in rows]
        med = lambda k: round(st.median([x[k] for x in vals if x.get(k) is not None]), 3) \
            if any(x.get(k) is not None for x in vals) else None
        summary[e] = {'version': data[e]['version'], 'pairs': n,
                      'pass_all': sum(1 for r in rows if not r['fails']),
                      'score_pct': round(100 * sum(1 for r in rows if not r['fails']) / n, 1) if n else 0.0,
                      'checks_pct': {k: round(100 * c / n, 1) if n else 0.0 for k, c in cat.items()},
                      'median_same_road': med('same_road'), 'median_len_ratio': med('len_ratio'),
                      'median_time_ratio': med('time_ratio'), 'median_ms': med('ms')}
    for e, rows in results.items():
        summary[e]['latency'] = latency([r['values'].get('ms') for r in rows if 'no route' not in ' '.join(r['fails'])])
        summary[e]['cold_ms'] = data[e].get('cold_ms')
        splits = sorted({p.get('split') for p in pairs if p.get('split')})
        if splits:
            by = {p['id']: p.get('split') for p in pairs}
            summary[e]['split_pct'] = {sp: round(100 * sum(1 for r in rows if by.get(r['pair']) == sp and not r['fails'])
                                                 / max(1, sum(1 for r in rows if by.get(r['pair']) == sp)), 1)
                                       for sp in splits}
    dm = summary.get('drivemate')
    passed = bool(dm and dm['pairs'] and dm['pass_all'] == dm['pairs'])
    return {'rung': rung, 'rules_checked': bool(rules), 'box': RUNGS[rung]['box'], 'pairs': len(pairs), 'passed': passed,
            'next_rung': (rung + 1 if passed and rung + 1 in RUNGS else rung) if dm else rung,
            'summary': summary, 'results': results}


def latency(values):
    """Distribution of routing times in ms (spec 7): nearest-rank percentiles, all routed pairs kept."""
    v = sorted(x for x in values if x is not None)
    if not v:
        return None
    pct = lambda q: v[min(len(v) - 1, max(0, math.ceil(q / 100 * len(v)) - 1))]
    return {'n': len(v), 'min': v[0], 'p50': pct(50), 'p90': pct(90), 'p95': pct(95), 'p99': pct(99), 'max': v[-1],
            'mean': round(st.fmean(v), 2), 'sd': round(st.pstdev(v), 2) if len(v) > 1 else 0.0,
            'local_p95_target_ms': LOCAL_P95_MS, 'local_p95_met': pct(95) <= LOCAL_P95_MS}


def to_markdown(res):
    out = [f"# Navigation ladder, rung {res['rung']}: {res['pairs']} pairs in box {res['box']}", '',
           f"**DriveMate {'PASSED' if res['passed'] else 'NOT YET'}** "
           f"- next run: rung {res['next_rung']}", '',
           'Map data (c) OpenStreetMap contributors, the same pinned snapshot for every engine.', '',
           '| Engine | All checks | Found | Legal | Ends | Roads | Length | Time | No U-turn | No service shortcut '
           '| Speed | Same road (median) | Length ratio | Time ratio | ms |', '|' + '---|' * 15]
    for e, s in res['summary'].items():
        c = s['checks_pct']
        out.append(f"| {e} | **{s['score_pct']} %** ({s['pass_all']}/{s['pairs']}) | {c['found']} | {c['legal']} | {c['ends']} | "
                   f"{c['roads']} | {c['length']} | {c['time']} | {c['uturns']} | {c['service']} | {c['speed']} | "
                   f"{s['median_same_road']} | {s['median_len_ratio']} | {s['median_time_ratio']} | {s['median_ms']} |")
    out += ['', '### Routing time (ms, routed pairs only; CI machine, not a phone)', '',
            '| Engine | n | min | P50 | P90 | P95 | P99 | max | mean | sd | first route (cold) | P95 <= 500 ms |',
            '|' + '---|' * 12]
    for e, s in res['summary'].items():
        L = s.get('latency')
        if L:
            out.append(f"| {e} | {L['n']} | {L['min']} | {L['p50']} | {L['p90']} | {L['p95']} | {L['p99']} | {L['max']} | "
                       f"{L['mean']} | {L['sd']} | {s.get('cold_ms') if s.get('cold_ms') is not None else '-'} | "
                       f"{'yes' if L['local_p95_met'] else 'NO'} |")
    if any(s.get('split_pct') for s in res['summary'].values()):
        out += ['', '| Engine | development pairs | validation pairs (held back) |', '|---|---|---|']
        for e, s in res['summary'].items():
            sp = s.get('split_pct', {})
            out.append(f"| {e} | {sp.get('development', '-')} % | {sp.get('validation', '-')} % |")
    out += ['', 'Each engine is checked against the legal route the *other* reference engines agree on, so the '
                'same rules rate them all.' + ('' if res.get('rules_checked') else ' Road rules were NOT checked '
                '(no diagnose.json).'), '']
    for e, rows in res['results'].items():
        for r in rows:
            for i in r.get('info', []):
                out.append(f"- `{r['pair']}` travel time (reported, not scored): {i.replace('travel time ', '', 1)}")
        bad = [r for r in rows if r['fails']]
        out.append(f"## {e}: {len(bad)} pair(s) with problems")
        for r in rows:
            if r.get('note') and not r['fails']:
                out.append(f"- `{r['pair']}` accepted alternative: {r['note']}")
        for r in bad:
            amb = f" (no agreed route: {r['ambiguous']})" if r.get('ambiguous') else ''
            out.append(f"- `{r['pair']}`{amb}: " + '; '.join(r['fails']))
        out.append('')
    return '\n'.join(out)


def main(argv=None):
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest='cmd', required=True)
    a = sub.add_parser('pairs')
    a.add_argument('pbf')
    a.add_argument('rung', type=int, choices=sorted(RUNGS))
    b = sub.add_parser('score')
    b.add_argument('results')
    b.add_argument('rung', type=int, choices=sorted(RUNGS))
    b.add_argument('--md')
    b.add_argument('--json')
    args = ap.parse_args(argv)
    if args.cmd == 'pairs':
        pts, unreachable = road_points(args.pbf, RUNGS[args.rung]['box'])
        if len(pts) < 50:
            raise SystemExit(f'too few road points: {len(pts)}')
        json.dump(make_pairs(pts, args.rung, unreachable), sys.stdout, indent=1)
        print()
        return 0
    res = score(args.results, args.rung)
    md = to_markdown(res)
    if args.md:
        Path(args.md).write_text(md + '\n', encoding='utf-8')
    if args.json:
        Path(args.json).write_text(json.dumps(res, indent=1) + '\n', encoding='utf-8')
    print(md)
    dm = res['summary'].get('drivemate')
    print(f"LADDER rung={res['rung']} drivemate={dm['score_pct'] if dm else 'NO-DATA'} passed={res['passed']} "
          f"next={res['next_rung']}")
    return 0


if __name__ == '__main__':
    sys.exit(main())
