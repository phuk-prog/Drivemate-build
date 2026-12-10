#!/usr/bin/env python3
"""Deterministic "wrong turn" faults, identical for every routing engine.

  faults.py data/gm.osm.pbf [pairs.json] [osrm_base_url] > faults.json

For about 100 of the `pack` pairs (the pairs inside DriveMate's offline pack) a fault is placed like this:
the planned route of the pair (taken once from OSRM, only to pick the junction) is walked; at a junction
that has 150 m or more of route behind it and 250 m or more ahead, the driver leaves the route on a different
outgoing drivable road and drives 80-150 m along it. The fault position is the OSM road vertex reached there
and the heading is the direction of travel away from the junction. Fault shape:

  {"id": "fault-000", "pair": "pack-short-03", "kind": "wrong_turn", "position": [lat, lon], "heading": deg,
   "along_m": distance along the planned route to the junction, "junction": [lat, lon] (last on-route point),
   "dest": [lat, lon], "wrong_m": metres driven down the wrong road, "wrong_highway": OSM highway value}

Every engine then gets the same position, heading and destination, so only the recovery differs. The road
graph comes from the same OSM extract the engines use (needs osmium-tool); OSRM is queried only here. Fixed seed.
The OSRM route itself is not committed (rule 3 of LEGAL.md), only the derived fault points."""
import json
import math
import random
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path

from pairs import HIGHWAYS, haversine

SEED = 20261211
TARGET = 100
MIN_BEHIND_M, MIN_AHEAD_M = 150, 250
WRONG_M = (80, 150)
MIN_OFF_ROUTE_M = 40  # the fault position must be at least this far from the planned route
PACK_BBOX = (53.365, -2.245, 53.425, -2.135)  # south, west, north, east
BBOX_MARGIN = 0.0008  # keep faults off the very edge of the pack
SNAP_M = 6


def key(lat, lon):
    return (round(lat * 1e6), round(lon * 1e6))


def latlon(k):
    return (k[0] / 1e6, k[1] / 1e6)


def dist(a, b):
    return haversine(latlon(a), latlon(b))


def bearing(a, b):
    la1, la2 = math.radians(a[0] / 1e6), math.radians(b[0] / 1e6)
    dl = math.radians((b[1] - a[1]) / 1e6)
    y = math.sin(dl) * math.cos(la2)
    x = math.cos(la1) * math.sin(la2) - math.sin(la1) * math.cos(la2) * math.cos(dl)
    return (math.degrees(math.atan2(y, x)) + 360) % 360


def turn_angle(a, b, c):
    d = abs(bearing(b, c) - bearing(a, b)) % 360
    return 360 - d if d > 180 else d


def oneway(tags):
    """+1 forward only, -1 reverse only, 0 both ways."""
    ow = str(tags.get('oneway', '')).lower()
    if ow == '-1':
        return -1
    if ow in ('yes', 'true', '1'):
        return 1
    if ow in ('no', 'false', '0'):
        return 0
    if tags.get('junction') in ('roundabout', 'circular') or tags.get('highway') in ('motorway', 'motorway_link'):
        return 1
    return 0


class Graph:
    """Drivable road graph keyed by (lat, lon) in micro-degrees; `out` honours one-way, `und` does not."""

    def __init__(self):
        self.out, self.und, self.tag = {}, {}, {}
        self._grid = None

    def add_way(self, coords, tags):
        if tags.get('access') in ('no', 'private') or tags.get('motor_vehicle') in ('no', 'private'):
            return
        direction = oneway(tags)
        pts = [key(lat, lon) for lon, lat in coords]
        for a, b in zip(pts, pts[1:]):
            if a == b:
                continue
            self.und.setdefault(a, set()).add(b)
            self.und.setdefault(b, set()).add(a)
            if direction >= 0:
                self.out.setdefault(a, set()).add(b)
            if direction <= 0:
                self.out.setdefault(b, set()).add(a)
            self.tag[(a, b)] = self.tag[(b, a)] = tags.get('highway', '')

    def snap(self, lat, lon, tol_m=SNAP_M):
        if self._grid is None:
            self._grid = {}
            for n in self.und:
                self._grid.setdefault((n[0] // 100, n[1] // 100), []).append(n)
        k = key(lat, lon)
        best, bd = None, tol_m
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                for n in self._grid.get((k[0] // 100 + dy, k[1] // 100 + dx), ()):
                    d = dist(n, k)
                    if d <= bd:
                        best, bd = n, d
        return best


def _seg_dist_m(p, a, b):
    """Distance in metres from p to segment a-b (local flat approximation; inputs are (lat, lon) degrees)."""
    k = math.cos(math.radians(p[0])) * 111320.0
    ax, ay, bx, by = (a[1] - p[1]) * k, (a[0] - p[0]) * 110540.0, (b[1] - p[1]) * k, (b[0] - p[0]) * 110540.0
    dx, dy = bx - ax, by - ay
    n = dx * dx + dy * dy
    t = 0.0 if n == 0 else max(0.0, min(1.0, -(ax * dx + ay * dy) / n))
    return math.hypot(ax + t * dx, ay + t * dy)


def distance_to_route(point, route):
    return min(_seg_dist_m(point, a, b) for a, b in zip(route, route[1:]))


def inside(p, margin=BBOX_MARGIN):
    s, w, n, e = PACK_BBOX
    return s + margin <= p[0] <= n - margin and w + margin <= p[1] <= e - margin


def walk(graph, junction, first, route_nodes, target_m):
    """Follow the road from the junction through `first`, straightest at forks, until target_m metres.
    Returns the list of nodes, or None on a dead end, a one-way trap or a return to the route."""
    path, length = [junction, first], dist(junction, first)
    while length < target_m:
        cur, prev = path[-1], path[-2]
        outs = [x for x in graph.out.get(cur, ()) if x != prev and x not in path]
        if not outs:
            return None
        nxt = min(outs, key=lambda x: (turn_angle(prev, cur, x), x))
        if nxt in route_nodes:
            return None
        path.append(nxt)
        length += dist(cur, nxt)
    return path


def make_fault(graph, route, rng):
    """One wrong turn on this planned route (list of [lat, lon]), or None if no junction qualifies."""
    nodes = [graph.snap(lat, lon) for lat, lon in route]
    cum = [0.0]
    for a, b in zip(route, route[1:]):
        cum.append(cum[-1] + haversine(a, b))
    total = cum[-1]
    route_nodes = {n for n in nodes if n is not None}
    cands = []
    for i in range(1, len(route) - 1):
        n = nodes[i]
        if n is None or not (MIN_BEHIND_M <= cum[i] <= total - MIN_AHEAD_M) or len(graph.und.get(n, ())) < 3:
            continue
        if not inside(latlon(n)):
            continue
        for nb in sorted(graph.out.get(n, ())):
            if nb != nodes[i - 1] and nb != nodes[i + 1] and nb not in route_nodes:
                cands.append((i, n, nb))
    rng.shuffle(cands)
    for i, n, nb in cands[:40]:
        path = walk(graph, n, nb, route_nodes, rng.uniform(*WRONG_M))
        if path is None:
            continue
        pos = path[-1]
        if not inside(latlon(pos)) or distance_to_route(latlon(pos), route) < MIN_OFF_ROUTE_M:
            continue
        back = path[0]
        for q in reversed(path[:-1]):  # direction over the last 15 m or more, so a tiny last edge cannot mislead
            back = q
            if dist(q, pos) >= 15:
                break
        return {'position': [round(pos[0] / 1e6, 6), round(pos[1] / 1e6, 6)], 'heading': round(bearing(back, pos)),
                'along_m': round(cum[i]), 'junction': [round(n[0] / 1e6, 6), round(n[1] / 1e6, 6)],
                'wrong_m': round(sum(dist(a, b) for a, b in zip(path, path[1:]))),
                'wrong_highway': graph.tag.get((path[-2], pos), '')}
    return None


def build_graph(pbf):
    s, w, n, e = PACK_BBOX
    m = 0.02  # routes may leave the pack area a little; the junctions we use stay inside it
    graph = Graph()
    with tempfile.TemporaryDirectory() as tmp:
        box, roads, seq = Path(tmp, 'box.pbf'), Path(tmp, 'roads.pbf'), Path(tmp, 'roads.geojsonseq')
        subprocess.run(['osmium', 'extract', '-b', f'{w - m},{s - m},{e + m},{n + m}', str(pbf), '-o', str(box),
                        '--overwrite'], check=True, capture_output=True)
        subprocess.run(['osmium', 'tags-filter', str(box), f'w/highway={HIGHWAYS}', '-o', str(roads), '--overwrite'],
                       check=True, capture_output=True)
        subprocess.run(['osmium', 'export', str(roads), '-f', 'geojsonseq', '-o', str(seq), '--overwrite'],
                       check=True, capture_output=True)
        for line in seq.read_text(encoding='utf-8').splitlines():
            line = line.strip('\x1e \t')
            if not line:
                continue
            f = json.loads(line)
            g = f.get('geometry') or {}
            coords = g.get('coordinates')
            if g.get('type') == 'Polygon':
                coords = coords[0]
            elif g.get('type') != 'LineString':
                continue
            graph.add_way(coords, f.get('properties') or {})
    return graph


def osrm_route(base, o, d):
    url = f'{base}/route/v1/driving/{o[1]},{o[0]};{d[1]},{d[0]}?overview=full&geometries=geojson&steps=false'
    with urllib.request.urlopen(url, timeout=60) as r:
        data = json.loads(r.read())
    if data.get('code') != 'Ok':
        raise ValueError(data.get('code', 'error'))
    return [[y, x] for x, y in data['routes'][0]['geometry']['coordinates']]


def generate(graph, pairs, route_of, target=TARGET):
    """pairs: list of pair dicts; route_of(pair) -> list of [lat, lon] or raises. Returns the fault list."""
    rng = random.Random(SEED)
    order = list(pairs)
    rng.shuffle(order)
    faults = []
    for p in order:
        if len(faults) >= target:
            break
        try:
            route = route_of(p)
        except Exception:
            continue
        f = make_fault(graph, route, rng)
        if f:
            faults.append(dict(pair=p['id'], dest=p['d'], **f))
    # Stable ids ordered by pair id, so the numbering does not depend on the shuffle.
    faults.sort(key=lambda f: f['pair'])
    return [{'id': f'fault-{n:03d}', 'pair': f['pair'], 'position': f['position'], 'heading': f['heading'],
             'along_m': f['along_m'], 'kind': 'wrong_turn', 'junction': f['junction'], 'dest': f['dest'],
             'wrong_m': f['wrong_m'], 'wrong_highway': f['wrong_highway']} for n, f in enumerate(faults)]


def main():
    pbf = sys.argv[1]
    pairs_path = sys.argv[2] if len(sys.argv) > 2 else str(Path(__file__).with_name('pairs.json'))
    base = sys.argv[3] if len(sys.argv) > 3 else 'http://localhost:5000'
    pairs = [p for p in json.load(open(pairs_path)) if p['set'] == 'pack']
    graph = build_graph(pbf)
    print(f'{len(graph.und)} road vertices, {len(pairs)} pack pairs', file=sys.stderr)
    faults = generate(graph, pairs, lambda p: osrm_route(base, p['o'], p['d']))
    if len(faults) < 80:
        raise SystemExit(f'only {len(faults)} faults could be placed')
    json.dump(faults, sys.stdout, indent=0)
    print()
    print(f'{len(faults)} faults', file=sys.stderr)


if __name__ == '__main__':
    main()
