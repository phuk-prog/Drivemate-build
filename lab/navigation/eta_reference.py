#!/usr/bin/env python3
"""Free-flow ETA reference model (v1): a documented yardstick for the travel time of a route geometry.

  eta_reference.py --pbf gm.osm.pbf --engines-dir artifacts --set pack --out-dir out

Given a route geometry ([lat, lon] list) the model matches it to OSM ways and adds up
  distance / (speed limit * FREE_FLOW_FACTOR)  +  fixed delays (roundabouts, signals, stops, turns).
It is a PROXY, not a measurement: no traffic, no real driver data. It is identical for every engine, so the
ratio "engine duration / reference" shows how each engine's speed assumptions differ on the same roads.
All constants live in MODEL below; the justification of each is in ETA_MODEL.md.
Map data (c) OpenStreetMap contributors (ODbL). Only derived numbers are written, never geometries.
"""
import argparse
import json
import math
import statistics
import subprocess
import sys
import tempfile
from pathlib import Path

MODEL_NAME = 'free-flow-v1'
MPH = 0.44704  # metres per second in one mile per hour

# ---------------------------------------------------------------- the ONE table of tunable constants
MODEL = {
    # Fraction of the limit actually driven on average with no traffic (cornering, small slow-downs, drivers
    # below the limit). Applied to posted and default speeds alike.
    'free_flow_factor': 0.85,
    # UK national default limits (mph) when a way has no usable maxspeed tag.
    'default_mph': {
        'motorway': 70, 'motorway_link': 40,
        'rural_dual': 70,            # trunk/primary/... with oneway=yes outside built-up areas
        'rural_single': 60,
        'rural_link': 40,
        'built_up': 30,              # street-lit / pavemented / residential roads
        'living_street': 20,
        'service': 15,
    },
    # Speed cap while circulating on a roundabout (mph), even if the entry road is faster.
    'roundabout_mph': 20,
    # Fixed delays in seconds, added once per event on the route.
    'delay_s': {
        'roundabout': 5.0,           # slowing, giving way and entering/exiting
        'signal': 15.0,              # junction traffic signal: expected wait (about half red-time on average)
        'crossing_signal': 5.0,      # signal-controlled pedestrian crossing (stops only on demand)
        'crossing_zebra': 2.0,       # marked/zebra/uncontrolled crossing: occasional yield
        'crossing_other': 0.5,       # highway=crossing without a type
        'stop': 6.0,                 # full stop sign
        'give_way': 2.5,
    },
    # Turn penalties in seconds by turn class. Driving is on the LEFT (UK): right turns cross traffic.
    'turn_s': {
        'slight_left': 1.0, 'slight_right': 1.5,    # 30-60 degrees
        'left': 3.0, 'right': 5.0,                   # 60-135 degrees
        'u_turn': 12.0,                              # over 135 degrees
    },
    'turn_slight_deg': 30.0,
    'turn_full_deg': 60.0,
    'turn_u_deg': 135.0,
    'turn_window_m': 25.0,           # arc length used to measure heading before/after a junction
    # Matching of the route to ways.
    'piece_m': 20.0,                 # route is cut into pieces of at most this length
    'match_tol_m': 15.0,             # maximum distance route piece -> way segment
    'match_heading_deg': 40.0,       # maximum heading difference (undirected)
    'heading_weight_m_per_deg': 0.1, # cost of heading difference when ranking candidates
    'min_matched_share': 0.90,       # below this the route is rejected (ok=false)
    'unmatched_mph': 30,             # speed assumed for unmatched pieces (built-up default)
    # Point features.
    'node_snap_m': 4.0,              # a signal/stop/crossing node counts if it lies this close to the route
    'node_merge_m': 30.0,            # hits of the same kind closer than this along the route count once
}

BUILT_UP_CLASSES = {'residential', 'living_street', 'service', 'unclassified_lit'}
LINKS = {'motorway_link', 'trunk_link', 'primary_link', 'secondary_link', 'tertiary_link'}
NODE_KIND_BY_VALUE = {'traffic_signals': 'signal', 'stop': 'stop', 'give_way': 'give_way'}
R_EARTH = 6371000.0


class Proj:
    """Local equirectangular projection to metres around lat0; accurate to well under 1% at city scale."""

    def __init__(self, lat0=53.4):
        self.ky = R_EARTH * math.pi / 180
        self.kx = self.ky * math.cos(math.radians(lat0))

    def xy(self, lat, lon):
        return lon * self.kx, lat * self.ky

    def latlon(self, x, y):
        return y / self.ky, x / self.kx


# ---------------------------------------------------------------- tag interpretation
def parse_maxspeed_mph(value):
    """Posted limit in mph from an OSM maxspeed value, or None when unusable ('none', 'signals', garbage).
    Bare numbers are km/h (OSM convention); '30 mph' is mph; lists take the minimum."""
    if value is None:
        return None
    best = None
    for part in str(value).replace(',', ';').split(';'):
        p = part.strip().lower()
        mph = None
        if p.endswith('mph'):
            try:
                mph = float(p[:-3].strip())
            except ValueError:
                mph = None
        elif p in ('uk:nsl_single',):
            mph = 60.0
        elif p in ('uk:nsl_dual', 'uk:motorway'):
            mph = 70.0
        elif p == 'walk':
            mph = 5.0
        else:
            try:
                mph = float(p) / 1.609344
            except ValueError:
                mph = None
        if mph is not None and mph > 0:
            best = mph if best is None else min(best, mph)
    return best


def way_speed_mph(tags, model=MODEL):
    """(speed_mph, source) where source is 'posted' or 'default'."""
    posted = parse_maxspeed_mph(tags.get('maxspeed'))
    if posted is not None:
        return posted, 'posted'
    d = model['default_mph']
    hw = tags.get('highway', '')
    lit = tags.get('lit') == 'yes' or tags.get('sidewalk') in ('both', 'left', 'right', 'separate', 'yes') \
        or tags.get('footway') in ('both', 'left', 'right')
    if hw == 'motorway':
        return d['motorway'], 'default'
    if hw == 'motorway_link':
        return d['motorway_link'], 'default'
    if hw == 'living_street':
        return d['living_street'], 'default'
    if hw == 'service':
        return d['service'], 'default'
    if hw == 'residential':
        return d['built_up'], 'default'
    if hw in LINKS:
        return (d['built_up'] if lit else d['rural_link']), 'default'
    # trunk, primary, secondary, tertiary, unclassified
    if lit:
        return d['built_up'], 'default'
    dual = tags.get('oneway') in ('yes', '1', 'true')
    return (d['rural_dual'] if dual else d['rural_single']), 'default'


def node_kind(tags):
    """Delay kind of a node, or None. Crossings are classified by their type."""
    hw = tags.get('highway')
    if hw in NODE_KIND_BY_VALUE:
        return NODE_KIND_BY_VALUE[hw]
    if hw == 'crossing':
        ctype = tags.get('crossing', '')
        if ctype == 'traffic_signals' or tags.get('crossing:signals') == 'yes':
            return 'crossing_signal'
        if ctype in ('zebra', 'uncontrolled', 'marked'):
            return 'crossing_zebra'
        if ctype in ('unmarked', 'no'):
            return None
        return 'crossing_other'
    return None


# ---------------------------------------------------------------- geometry helpers
def _dist_pt_seg(px, py, x1, y1, x2, y2):
    dx, dy = x2 - x1, y2 - y1
    l2 = dx * dx + dy * dy
    t = 0.0 if l2 == 0 else max(0.0, min(1.0, ((px - x1) * dx + (py - y1) * dy) / l2))
    return math.hypot(px - (x1 + t * dx), py - (y1 + t * dy))


def _bearing(x1, y1, x2, y2):
    return math.degrees(math.atan2(x2 - x1, y2 - y1)) % 360


def _undirected_diff(a, b):
    d = abs(a - b) % 180
    return min(d, 180 - d)


def _signed_diff(a, b):
    """Heading change from a to b in (-180, 180]; positive = clockwise = a right turn."""
    d = (b - a + 180) % 360 - 180
    return 180.0 if d == -180 else d


class WaysIndex:
    """Grid index of way segments and delay nodes. Build with add_way / add_node, query via the model."""

    def __init__(self, lat0=53.4, cell_m=50.0):
        self.proj = Proj(lat0)
        self.cell = cell_m
        self.ways = []        # per way: dict(speed_mph, source, roundabout, highway)
        self.segs = []        # (x1, y1, x2, y2, way_idx, bearing)
        self.grid = {}        # cell -> [seg idx]
        self.nodes = []       # (x, y, kind)
        self.node_grid = {}

    def _cells(self, x1, y1, x2, y2, pad=0.0):
        c = self.cell
        for cx in range(int(math.floor((min(x1, x2) - pad) / c)), int(math.floor((max(x1, x2) + pad) / c)) + 1):
            for cy in range(int(math.floor((min(y1, y2) - pad) / c)), int(math.floor((max(y1, y2) + pad) / c)) + 1):
                yield cx, cy

    def add_way(self, coords, tags, model=MODEL):
        mph, source = way_speed_mph(tags, model)
        rb = tags.get('junction') in ('roundabout', 'circular')
        wid = len(self.ways)
        self.ways.append({'speed_mph': mph, 'source': source, 'roundabout': rb, 'highway': tags.get('highway', '')})
        pts = [self.proj.xy(lat, lon) for lat, lon in coords]
        for (x1, y1), (x2, y2) in zip(pts, pts[1:]):
            if x1 == x2 and y1 == y2:
                continue
            sid = len(self.segs)
            self.segs.append((x1, y1, x2, y2, wid, _bearing(x1, y1, x2, y2)))
            for cell in self._cells(x1, y1, x2, y2):
                self.grid.setdefault(cell, []).append(sid)
        return wid

    def add_node(self, lat, lon, kind):
        x, y = self.proj.xy(lat, lon)
        nid = len(self.nodes)
        self.nodes.append((x, y, kind))
        self.node_grid.setdefault((int(math.floor(x / self.cell)), int(math.floor(y / self.cell))), []).append(nid)

    def nearest_way(self, x1, y1, x2, y2, model=MODEL):
        """Way index of the best segment for a route piece, or None."""
        mx, my = (x1 + x2) / 2, (y1 + y2) / 2
        tol = model['match_tol_m']
        piece_len = math.hypot(x2 - x1, y2 - y1)
        hd = _bearing(x1, y1, x2, y2) if piece_len >= 2.0 else None
        c = self.cell
        cx, cy = int(math.floor(mx / c)), int(math.floor(my / c))
        r = int(math.ceil(tol / c))
        seen, best, best_cost = set(), None, None
        for ix in range(cx - r, cx + r + 1):
            for iy in range(cy - r, cy + r + 1):
                for sid in self.grid.get((ix, iy), ()):
                    if sid in seen:
                        continue
                    seen.add(sid)
                    sx1, sy1, sx2, sy2, wid, sb = self.segs[sid]
                    d = _dist_pt_seg(mx, my, sx1, sy1, sx2, sy2)
                    if d > tol:
                        continue
                    ang = 0.0
                    if hd is not None:
                        ang = _undirected_diff(hd, sb)
                        if ang > model['match_heading_deg']:
                            continue
                    cost = d + ang * model['heading_weight_m_per_deg']
                    if best_cost is None or cost < best_cost:
                        best, best_cost = wid, cost
        return best

    def nodes_near_piece(self, x1, y1, x2, y2, snap):
        out = []
        for cell in self._cells(x1, y1, x2, y2, pad=snap):
            for nid in self.node_grid.get(cell, ()):
                x, y, kind = self.nodes[nid]
                if _dist_pt_seg(x, y, x1, y1, x2, y2) <= snap:
                    out.append((nid, kind))
        return out


# ---------------------------------------------------------------- the model
def _pieces(pts, max_len):
    """Cut the projected polyline into pieces <= max_len: list of (x1, y1, x2, y2)."""
    out = []
    for (x1, y1), (x2, y2) in zip(pts, pts[1:]):
        length = math.hypot(x2 - x1, y2 - y1)
        if length == 0:
            continue
        n = max(1, int(math.ceil(length / max_len)))
        for k in range(n):
            a, b = k / n, (k + 1) / n
            out.append((x1 + (x2 - x1) * a, y1 + (y2 - y1) * a, x1 + (x2 - x1) * b, y1 + (y2 - y1) * b))
    return out


def _point_at(pieces, cum, s):
    """Point at arc position s (clamped) along the pieces."""
    s = max(0.0, min(cum[-1], s))
    lo, hi = 0, len(pieces) - 1
    while lo < hi:
        mid = (lo + hi) // 2
        if cum[mid + 1] < s:
            lo = mid + 1
        else:
            hi = mid
    x1, y1, x2, y2 = pieces[lo]
    seg = cum[lo + 1] - cum[lo]
    t = 0.0 if seg == 0 else (s - cum[lo]) / seg
    return x1 + (x2 - x1) * t, y1 + (y2 - y1) * t


def _turn_class(delta, model):
    a = abs(delta)
    right = delta > 0
    if a >= model['turn_u_deg']:
        return 'u_turn'
    if a >= model['turn_full_deg']:
        return 'right' if right else 'left'
    if a >= model['turn_slight_deg']:
        return 'slight_right' if right else 'slight_left'
    return None


def reference_detail(geometry, ways_index, model=MODEL):
    """Full result for one route: seconds, matched_share, ok, distance_m and a breakdown of the time.
    geometry is a list of [lat, lon]. ok is False when too little of the route could be matched to ways."""
    empty = {'seconds': None, 'ok': False, 'matched_share': 0.0, 'distance_m': 0.0, 'breakdown': {}}
    if not geometry or len(geometry) < 2:
        return empty
    proj = ways_index.proj
    pts = [proj.xy(p[0], p[1]) for p in geometry]
    pieces = _pieces(pts, model['piece_m'])
    if not pieces:
        return empty
    lens = [math.hypot(x2 - x1, y2 - y1) for x1, y1, x2, y2 in pieces]
    cum = [0.0]
    for ln in lens:
        cum.append(cum[-1] + ln)
    total = cum[-1]

    wids = [ways_index.nearest_way(*pc, model=model) for pc in pieces]
    # A single unmatched piece between two pieces of the same way is a matching glitch, not a gap.
    for i in range(1, len(wids) - 1):
        if wids[i] is None and wids[i - 1] is not None and wids[i - 1] == wids[i + 1]:
            wids[i] = wids[i - 1]
    matched_len = sum(ln for ln, w in zip(lens, wids) if w is not None)
    share = matched_len / total if total else 0.0

    ff = model['free_flow_factor']
    drive_s = 0.0
    for ln, w in zip(lens, wids):
        if w is None:
            mph = model['unmatched_mph']
        else:
            info = ways_index.ways[w]
            mph = info['speed_mph']
            if info['roundabout']:
                mph = min(mph, model['roundabout_mph'])
        drive_s += ln / (mph * MPH * ff)

    # Roundabouts: one delay per entry.
    rb_n = 0
    prev_rb = False
    for w in wids:
        is_rb = w is not None and ways_index.ways[w]['roundabout']
        if is_rb and not prev_rb:
            rb_n += 1
        if w is not None:
            prev_rb = is_rb
    rb_s = rb_n * model['delay_s']['roundabout']

    # Signals, stops, crossings: nodes within snap distance of the route, merged when close along the route.
    hits = {}
    for i, pc in enumerate(pieces):
        for nid, kind in ways_index.nodes_near_piece(*pc, model['node_snap_m']):
            if nid not in hits:
                hits[nid] = (cum[i] + lens[i] / 2, kind)
    node_s, node_counts = 0.0, {}
    by_kind = {}
    for s, kind in hits.values():
        by_kind.setdefault(kind, []).append(s)
    for kind, arcs in by_kind.items():
        arcs.sort()
        last = None
        for s in arcs:
            if last is None or s - last > model['node_merge_m']:
                node_s += model['delay_s'][kind]
                node_counts[kind] = node_counts.get(kind, 0) + 1
            last = s

    # Turns: where the matched way changes, measure the heading change around that point.
    turn_s, turn_counts = 0.0, {}
    last_w = None
    for i, w in enumerate(wids):
        if w is None:
            continue
        if last_w is not None and w != last_w:
            if not (ways_index.ways[w]['roundabout'] or ways_index.ways[last_w]['roundabout']):
                s = cum[i]
                win = model['turn_window_m']
                p0 = _point_at(pieces, cum, s - win)
                p1 = _point_at(pieces, cum, s)
                p2 = _point_at(pieces, cum, s + win)
                if p0 != p1 and p1 != p2:
                    delta = _signed_diff(_bearing(*p0, *p1), _bearing(*p1, *p2))
                    cls = _turn_class(delta, model)
                    if cls:
                        turn_s += model['turn_s'][cls]
                        turn_counts[cls] = turn_counts.get(cls, 0) + 1
        last_w = w

    seconds = drive_s + rb_s + node_s + turn_s
    ok = share >= model['min_matched_share']
    return {
        'seconds': seconds if ok else None, 'ok': ok, 'matched_share': share, 'distance_m': total,
        'breakdown': {'drive_s': drive_s, 'roundabout_s': rb_s, 'node_s': node_s, 'turn_s': turn_s,
                      'roundabouts': rb_n, 'nodes': node_counts, 'turns': turn_counts},
    }


def reference_seconds(geometry, ways_index, model=MODEL):
    """Reference travel time in seconds, or None when the route could not be matched well enough."""
    return reference_detail(geometry, ways_index, model)['seconds']


# ---------------------------------------------------------------- OSM extraction and CLI (needs osmium-tool)
def _geojson_features(path):
    for line in Path(path).read_text(encoding='utf-8').splitlines():
        line = line.strip('\x1e \t')
        if line:
            yield json.loads(line)


def build_index_from_pbf(pbf, bbox=None, lat0=53.4):
    """bbox = (south, west, north, east). Roads, and the nodes carrying signals/crossings/stop/give-way."""
    index = WaysIndex(lat0=lat0)
    with tempfile.TemporaryDirectory() as tmp:
        src = str(pbf)
        if bbox:
            s, w, n, e = bbox
            box = str(Path(tmp, 'box.pbf'))
            subprocess.run(['osmium', 'extract', '-b', f'{w},{s},{e},{n}', src, '-o', box, '--overwrite'],
                           check=True, capture_output=True)
            src = box
        roads = str(Path(tmp, 'roads.pbf'))
        seq = str(Path(tmp, 'roads.geojsonseq'))
        subprocess.run(['osmium', 'tags-filter', src, 'w/highway', 'n/highway=traffic_signals,crossing,stop,give_way',
                        '-o', roads, '--overwrite'], check=True, capture_output=True)
        subprocess.run(['osmium', 'export', roads, '-f', 'geojsonseq', '-o', seq, '--overwrite'],
                       check=True, capture_output=True)
        for feat in _geojson_features(seq):
            geom = feat.get('geometry') or {}
            tags = feat.get('properties') or {}
            if geom.get('type') == 'Point':
                kind = node_kind(tags)
                if kind:
                    lon, lat = geom['coordinates'][:2]
                    index.add_node(lat, lon, kind)
            elif geom.get('type') in ('LineString', 'Polygon') and 'highway' in tags:
                if tags['highway'] not in ROUTABLE:
                    continue
                coords = geom['coordinates'] if geom['type'] == 'LineString' else geom['coordinates'][0]
                index.add_way([(lat, lon) for lon, lat in coords], tags)
    return index


ROUTABLE = {'motorway', 'motorway_link', 'trunk', 'trunk_link', 'primary', 'primary_link', 'secondary',
            'secondary_link', 'tertiary', 'tertiary_link', 'unclassified', 'residential', 'living_street', 'service'}


def load_engine_results(root):
    """{engine: [rows]} from every results json under root that has rows with geometry."""
    out = {}
    for f in sorted(Path(root).rglob('*.json')):
        try:
            j = json.loads(f.read_text(encoding='utf-8'))
        except (ValueError, OSError):
            continue
        if not isinstance(j, dict) or 'engine' not in j or not isinstance(j.get('rows'), list):
            continue
        rows = [r for r in j['rows'] if isinstance(r, dict) and r.get('geometry')]
        if rows:
            out.setdefault(str(j['engine']), []).extend(rows)
    return out


def summarize(engine_stats):
    lines = ['# ETA reference model summary', '',
             f'Model `{MODEL_NAME}` is a PROXY (free-flow speed limits plus fixed junction delays); it is not measured '
             'travel time. Ratio = engine duration / reference, so above 1 means the engine is slower than the model.',
             'Map data (c) OpenStreetMap contributors.', '',
             '| engine | routes | referenced | dropped (<90% matched) | median matched share | median ratio | p10 | p90 '
             '| mean engine km/h | mean reference km/h |',
             '|---|---|---|---|---|---|---|---|---|---|']
    for eng, st in sorted(engine_stats.items()):
        ratios = sorted(st['ratios'])

        def pct(q):
            return ratios[min(len(ratios) - 1, int(q * len(ratios)))] if ratios else float('nan')

        lines.append(
            f"| {eng} | {st['routes']} | {len(ratios)} | {st['dropped']} | "
            f"{statistics.median(st['shares']) if st['shares'] else 0:.3f} | "
            f"{statistics.median(ratios) if ratios else float('nan'):.3f} | {pct(0.1):.3f} | {pct(0.9):.3f} | "
            f"{st['eng_kmh']:.1f} | {st['ref_kmh']:.1f} |")
    lines += ['', '## Where the reference time goes (share of reference seconds; events per route)', '',
              '| engine | driving | roundabouts | signals/stops/crossings | turns | events per route |',
              '|---|---|---|---|---|---|']
    for eng, st in sorted(engine_stats.items()):
        tot = sum(st['parts'].values()) or 1.0
        n = max(1, len(st['ratios']))
        ev = ', '.join(f'{k} {v / n:.2f}' for k, v in sorted(st['events'].items()))
        p = st['parts']
        lines.append(f"| {eng} | {p.get('drive_s', 0) / tot:.1%} | {p.get('roundabout_s', 0) / tot:.1%} | "
                     f"{p.get('node_s', 0) / tot:.1%} | {p.get('turn_s', 0) / tot:.1%} | {ev} |")
    return '\n'.join(lines) + '\n'


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--pbf', required=True)
    ap.add_argument('--engines-dir', required=True, help='folder holding downloaded engine result json files')
    ap.add_argument('--set', default='pack')
    ap.add_argument('--bbox', default='53.315,-2.295,53.475,-2.085',
                    help='south,west,north,east to clip the map to (pack area plus about 5 km)')
    ap.add_argument('--out-dir', default='.')
    a = ap.parse_args(argv)

    bbox = tuple(float(v) for v in a.bbox.split(',')) if a.bbox else None
    index = build_index_from_pbf(a.pbf, bbox, lat0=sum(bbox[0::2]) / 2 if bbox else 53.4)
    print(f'index: {len(index.ways)} ways, {len(index.segs)} segments, {len(index.nodes)} nodes', file=sys.stderr)
    results = load_engine_results(a.engines_dir)
    rows_out, stats, detail = {}, {}, {}
    for eng, rows in results.items():
        st = {'routes': 0, 'dropped': 0, 'shares': [], 'ratios': [], 'eng_m': 0.0, 'eng_s': 0.0, 'ref_m': 0.0,
              'ref_s': 0.0, 'parts': {}, 'events': {}}
        rows_out[eng], detail[eng] = {}, {}
        for r in rows:
            if r.get('set') != a.set or not r.get('ok'):
                continue
            st['routes'] += 1
            d = reference_detail(r['geometry'], index)
            st['shares'].append(d['matched_share'])
            detail[eng][r['id']] = {'matched_share': round(d['matched_share'], 4), 'ok': d['ok'],
                                    'distance_m': round(d['distance_m'], 1),
                                    'reference_s': round(d['seconds'], 1) if d['ok'] else None}
            if not d['ok']:
                st['dropped'] += 1
                continue
            rows_out[eng][r['id']] = round(d['seconds'], 2)
            for k in ('drive_s', 'roundabout_s', 'node_s', 'turn_s'):
                st['parts'][k] = st['parts'].get(k, 0.0) + d['breakdown'][k]
            for grp in ('nodes', 'turns'):
                for k, v in d['breakdown'][grp].items():
                    st['events'][k] = st['events'].get(k, 0) + v
            st['events']['roundabouts'] = st['events'].get('roundabouts', 0) + d['breakdown']['roundabouts']
            if r.get('duration_s'):
                st['ratios'].append(r['duration_s'] / d['seconds'])
                st['eng_m'] += r.get('distance_m') or d['distance_m']
                st['eng_s'] += r['duration_s']
                st['ref_m'] += d['distance_m']
                st['ref_s'] += d['seconds']
        st['eng_kmh'] = 3.6 * st['eng_m'] / st['eng_s'] if st['eng_s'] else 0.0
        st['ref_kmh'] = 3.6 * st['ref_m'] / st['ref_s'] if st['ref_s'] else 0.0
        stats[eng] = st
    out = Path(a.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    (out / 'eta_reference.json').write_text(json.dumps({'model': MODEL_NAME, 'rows': rows_out}), encoding='utf-8')
    (out / 'eta_reference_detail.json').write_text(json.dumps({'model': MODEL_NAME, 'rows': detail}),
                                                   encoding='utf-8')
    (out / 'eta_reference_summary.md').write_text(summarize(stats), encoding='utf-8')
    print(summarize(stats))
    return 0


if __name__ == '__main__':
    sys.exit(main())
