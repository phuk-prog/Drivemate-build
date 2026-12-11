#!/usr/bin/env python3
"""diagnose.py CLIP.osm.pbf RESULTS_DIR RUNG [--md OUT.md] [--json OUT.json]

Matches every engine's route for every ladder pair to the OSM roads it drives, then reports exact rule breaks and
where an engine's roads differ from the expected route:

  wrong-way      driving against oneway=yes / -1 (roundabouts count as one-way)
  no-entry       access / vehicle / motor_vehicle / motorcar = no or private, or a road type cars may not use
  banned-turn    a no_* turn restriction taken, or an only_* restriction ignored (same from-way and via-node)
  gate/barrier   passes a barrier node that blocks cars (gate with access=no/private, bollard, ...)

Only way ids, road types and rule tags are written, never names (see LEGAL.md). Needs `pip install osmium`.
"""
import argparse
import json
import math
import sys
from pathlib import Path

import osmium

import eta_reference

import ladder

CAR_HIGHWAYS = {'motorway', 'motorway_link', 'trunk', 'trunk_link', 'primary', 'primary_link', 'secondary',
                'secondary_link', 'tertiary', 'tertiary_link', 'unclassified', 'residential', 'living_street',
                'service', 'road', 'track'}
ALL_HIGHWAYS = CAR_HIGHWAYS | {'pedestrian', 'footway', 'cycleway', 'path', 'busway', 'bus_guideway', 'steps',
                               'bridleway', 'construction', 'proposed'}
NO = {'no', 'private', 'agricultural', 'forestry', 'delivery', 'customers', 'destination_only'}
BLOCKING_BARRIERS = {'bollard', 'block', 'jersey_barrier', 'chain', 'kerb', 'log', 'rope', 'height_restrictor'}
KEEP_TAGS = ('highway', 'oneway', 'junction', 'access', 'vehicle', 'motor_vehicle', 'motorcar', 'maxspeed', 'lanes',
             'service', 'bus', 'psv', 'bicycle', 'area', 'surface', 'motor_vehicle:conditional',
             'motorcar:conditional', 'access:conditional', 'vehicle:conditional')
MATCH_M = 7.0


class Reader(osmium.SimpleHandler):
    def __init__(self, box):
        super().__init__()
        self.box = box
        self.ways, self.restrictions, self.barriers = {}, [], {}
        self.via_way_restrictions = []

    def node(self, n):
        b = n.tags.get('barrier')
        if not b:
            return
        acc = n.tags.get('motor_vehicle') or n.tags.get('motorcar') or n.tags.get('vehicle') or n.tags.get('access')
        if (b in BLOCKING_BARRIERS and acc not in ('yes', 'designated', 'permissive')) or acc in NO:
            kind = n.tags.get('bollard', '')
            self.barriers[n.id] = (n.location.lat, n.location.lon, b + (f' ({kind})' if kind else ''), acc or '')

    def way(self, w):
        hw = w.tags.get('highway')
        if hw not in ALL_HIGHWAYS:
            return
        try:
            nodes = [(n.ref, n.lat, n.lon) for n in w.nodes]
        except osmium.InvalidLocationError:
            return
        self.ways[w.id] = {'tags': {k: w.tags.get(k) for k in KEEP_TAGS if w.tags.get(k)}, 'nodes': nodes}

    def relation(self, r):
        kind = r.tags.get('restriction') or r.tags.get('restriction:motorcar') or r.tags.get('restriction:motor_vehicle')
        if r.tags.get('type') != 'restriction' or not kind:
            return
        m = {'from': [], 'via': [], 'to': []}
        for x in r.members:
            if x.role in m:
                m[x.role].append((x.type, x.ref))
        via_ways = [ref for ty, ref in m['via'] if ty == 'w']
        if len(m['from']) == 1 and len(m['to']) == 1 and via_ways:
            self.via_way_restrictions.append({'id': r.id, 'kind': kind, 'from': m['from'][0][1], 'vias': via_ways,
                                              'to': m['to'][0][1]})
            return
        if len(m['from']) == 1 and len(m['to']) == 1 and len(m['via']) == 1 and m['via'][0][0] == 'n':
            self.restrictions.append({'id': r.id, 'kind': kind, 'from': m['from'][0][1], 'via': m['via'][0][1],
                                      'to': m['to'][0][1]})


def oneway_sign(tags):
    o = tags.get('oneway', '')
    if o in ('yes', 'true', '1'):
        return 1
    if o == '-1' or o == 'reverse':
        return -1
    if o == 'no':
        return 0
    if tags.get('junction') in ('roundabout', 'circular') or tags.get('highway') in ('motorway',):
        return 1
    return 0


def no_entry(tags):
    hw = tags.get('highway')
    if hw not in CAR_HIGHWAYS:
        return f'highway={hw}'
    for k in ('motorcar', 'motor_vehicle', 'vehicle', 'access'):
        v = tags.get(k)
        if v:
            if v in NO:
                return f'{k}={v}'
            break
    for k in ('motorcar:conditional', 'motor_vehicle:conditional', 'vehicle:conditional', 'access:conditional'):
        v = tags.get(k, '')
        if v.split('@')[0].strip() in NO:
            return f'{k}={v} (part-time ban)'
    return ''


def bus_street(tags):
    """A street designated for buses where bicycles are private and cars are not explicitly allowed."""
    if tags.get('bus') in ('designated',) or tags.get('psv') in ('designated',):
        if not any(tags.get(k) in ('yes', 'designated', 'destination') for k in ('motorcar', 'motor_vehicle', 'vehicle', 'access')):
            return 'bus=designated, cars not explicitly allowed'
    return ''


class Net:
    CELL = 20.0

    def __init__(self, reader):
        self.r = reader
        self._closed = {}
        self.grid = {}
        for wid, w in reader.ways.items():
            pts = w['nodes']
            for k in range(len(pts) - 1):
                a, b = ladder.xy(pts[k][1:]), ladder.xy(pts[k + 1][1:])
                for i in range(int(min(a[0], b[0]) // self.CELL) - 1, int(max(a[0], b[0]) // self.CELL) + 2):
                    for j in range(int(min(a[1], b[1]) // self.CELL) - 1, int(max(a[1], b[1]) // self.CELL) + 2):
                        self.grid.setdefault((i, j), []).append((wid, k, a, b))

    CLOSED_WAY_PENALTY_M = 1.0
    AGAINST_ONEWAY_PENALTY_M = 1.0

    def closed_to_cars(self, wid):
        if wid not in self._closed:
            self._closed[wid] = bool(no_entry(self.r.ways[wid]['tags']))
        return self._closed[wid]

    def match(self, geometry):
        """Sequence of (way id, +1 along the way / -1 against it, first point index) for a route."""
        pts = ladder.resample(geometry, 4.0)
        seq = []
        for n in range(len(pts) - 1):
            p, q = pts[n], pts[n + 1]
            hx, hy = q[0] - p[0], q[1] - p[1]
            hl = math.hypot(hx, hy) or 1
            best = None
            for wid, k, a, b in self.grid.get((int(p[0] // self.CELL), int(p[1] // self.CELL)), ()):
                d = ladder.seg_dist(p, a, b)
                if d > MATCH_M:
                    continue
                sx, sy = b[0] - a[0], b[1] - a[1]
                sl = math.hypot(sx, sy) or 1
                cos = (hx * sx + hy * sy) / (hl * sl)
                if abs(cos) < 0.7:
                    continue
                score = d - 3 * abs(cos)
                ow = oneway_sign(self.r.ways[wid]['tags'])
                if ow and ow != (1 if cos > 0 else -1):
                    score += self.AGAINST_ONEWAY_PENALTY_M  # beside a road that allows this direction, prefer it
                if self.closed_to_cars(wid):
                    score += self.CLOSED_WAY_PENALTY_M  # beside a real road, the road is the likelier match
                if best is None or score < best[0]:
                    best = (score, wid, 1 if cos > 0 else -1)
            if best and (not seq or seq[-1][:2] != (best[1], best[2])):
                seq.append((best[1], best[2], n))
        # drop one-sample flickers onto crossing ways
        return [s for i, s in enumerate(seq)
                if not (0 < i < len(seq) - 1 and seq[i - 1][0] == seq[i + 1][0]
                        and (seq[i + 1][2] - s[2]) <= 2)], pts

    def shared_node(self, a, b):
        na = {n[0] for n in self.r.ways[a]['nodes']}
        for n in self.r.ways[b]['nodes']:
            if n[0] in na:
                return n[0]
        return None

    def turns_back(self, a, sa, b, sb, via):
        """True when driving from way a into way b at node via turns the car round (>= 135 degrees).
        When the geometry cannot tell, the restriction is applied."""
        na, nb = self.r.ways[a]['nodes'], self.r.ways[b]['nodes']
        ia = next((i for i, n in enumerate(na) if n[0] == via), None)
        ib = next((i for i, n in enumerate(nb) if n[0] == via), None)
        if ia is None or ib is None:
            return True
        prev = na[ia - 1 if sa > 0 else ia + 1] if 0 <= (ia - 1 if sa > 0 else ia + 1) < len(na) else None
        nxt = nb[ib + 1 if sb > 0 else ib - 1] if 0 <= (ib + 1 if sb > 0 else ib - 1) < len(nb) else None
        if prev is None or nxt is None:
            return True
        here = na[ia]

        def bearing(p, q):
            return math.degrees(math.atan2((q[2] - p[2]) * math.cos(math.radians(p[1])), q[1] - p[1]))
        return abs((bearing(here, nxt) - bearing(prev, here) + 180) % 360 - 180) >= 135

    def via_way_problems(self, seq, pts):
        """no_* / only_* restrictions that run through connecting roads: from-road, via road(s), to-road."""
        out, ways = [], [s[0] for s in seq]
        for r in self.r.via_way_restrictions:
            f, vias, t = r['from'], set(r['vias']), r['to']
            if f not in self.r.ways or t not in self.r.ways or not vias <= set(self.r.ways):
                continue
            junction = set.intersection({n[0] for n in self.r.ways[f]['nodes']},
                                        set().union(*({n[0] for n in self.r.ways[v]['nodes']} for v in vias)))
            for i, w in enumerate(ways):
                if w != f or i + 1 >= len(ways):
                    continue
                j = i + 1
                nxt = ways[j]
                if nxt == f:
                    continue
                entered = nxt in vias
                while j < len(ways) and ways[j] in vias:
                    j += 1
                end = ways[j] if j < len(ways) else None
                if r['kind'].startswith('no_'):
                    bad = entered and end == t
                else:
                    bad = bool(junction) and self.shared_node(f, nxt) in junction and nxt not in vias and nxt != t \
                        or entered and end is not None and end != t
                if bad:
                    out.append({'kind': 'banned-turn', 'restriction': r['id'], 'rule': r['kind'] + ' (via way)',
                                'from_way': f, 'to_way': end if entered else nxt, 'at': ladder.latlon(*pts[seq[i + 1][2]])})
        return out

    def problems(self, geometry):
        seq, pts = self.match(geometry)
        out = []
        for wid, sign, k in seq:
            t = self.r.ways[wid]['tags']
            ow = oneway_sign(t)
            where = ladder.latlon(*pts[k])
            if ow and ow != sign:
                out.append({'kind': 'wrong-way', 'way': wid, 'at': where, 'tags': t})
            ne = no_entry(t)
            if ne:
                out.append({'kind': 'no-entry', 'way': wid, 'at': where, 'why': ne, 'tags': t})
            bs = bus_street(t)
            if bs:
                out.append({'kind': 'bus-street', 'way': wid, 'at': where, 'why': bs, 'tags': t})
        ways = [s[0] for s in seq]
        for (a, sa, _), (b, sb, k) in zip(seq, seq[1:]):
            if a == b:
                continue
            via = self.shared_node(a, b)
            if via is None:
                continue
            na, nb = self.r.ways[a]['nodes'], self.r.ways[b]['nodes']
            # A real turn leaves `a` at the via node and enters `b` there. Two roads merging into one (both driven
            # towards the via node) is a matching flicker, not a turn.
            exit_a = na[-1][0] if sa > 0 else na[0][0]
            entry_b = nb[0][0] if sb > 0 else nb[-1][0]
            mid_a = via in {n[0] for n in na[1:-1]}
            mid_b = via in {n[0] for n in nb[1:-1]}
            if not ((via == exit_a or mid_a) and (via == entry_b or mid_b)):
                continue
            for r in self.r.restrictions:
                if r['from'] != a or r['via'] != via:
                    continue
                if r['kind'].endswith('u_turn') and not self.turns_back(a, sa, b, sb, via):
                    continue  # tagged U-turn, but the road carries straight on (one road split in two ways)
                if (r['kind'].startswith('no_') and r['to'] == b) or (r['kind'].startswith('only_') and r['to'] != b):
                    out.append({'kind': 'banned-turn', 'restriction': r['id'], 'rule': r['kind'], 'from_way': a,
                                'to_way': b, 'at': ladder.latlon(*pts[k])})
        out.extend(self.via_way_problems(seq, pts))
        passed = set()
        for wid in set(ways):
            passed |= {n[0] for n in self.r.ways[wid]['nodes']}
        for nid, (lat, lon, b, acc) in self.r.barriers.items():
            if nid in passed and any(ladder.dist(g, (lat, lon)) < 6 for g in geometry):
                out.append({'kind': 'gate/barrier', 'node': nid, 'barrier': b, 'access': acc,
                            'at': [round(lat, 6), round(lon, 6)]})
        info = {'uturns': 0, 'service_m': 0}
        for i in range(1, len(seq)):
            a, b = seq[i - 1], seq[i]
            if a[0] == b[0] and a[1] != b[1]:
                info['uturns'] += 1  # same road, opposite direction
            elif i >= 2 and seq[i - 2][0] == b[0] and seq[i - 2][1] != b[1] and (b[2] - a[2]) * 4 <= 40:
                info['uturns'] += 1  # out and back over a short side road
        total = len(pts) * 4
        for i, (wid, sign, k) in enumerate(seq):
            end = seq[i + 1][2] if i + 1 < len(seq) else len(pts)
            if self.r.ways[wid]['tags'].get('highway') == 'service':
                info['service_m'] += sum(1 for n in range(k, end) if 50 <= n * 4 <= total - 50) * 4
        self.info = info
        seen, uniq = set(), []
        for x in out:
            key = (x['kind'], x.get('way'), x.get('restriction'), x.get('node'))
            if key not in seen:
                seen.add(key)
                uniq.append(x)
        return uniq, ways


def road_mix(net, ways_a, ways_b):
    """Ways used by a but not by b: id, length on route not computed, just the rule tags."""
    only = [w for w in dict.fromkeys(ways_a) if w not in set(ways_b)]
    return [{'way': w, 'tags': net.r.ways[w]['tags']} for w in only]


def run(pbf, results, rung):
    reader = Reader(ladder.RUNGS[rung]['box'])
    reader.apply_file(str(pbf), locations=True)
    net = Net(reader)
    data = ladder.load(results)
    pairs = [p for p in json.loads(Path(results, 'pairs.json').read_text()) if p.get('band') == f'rung{rung}']
    out = {'rules': {}, 'quality': {}, 'differences': {}}
    ref_index = reference_index(pbf)
    for e in data:
        out['rules'][e], out['quality'][e] = {}, {}
        for p in pairs:
            row = data[e]['rows'].get(p['id'])
            if row and row.get('ok') and row.get('geometry'):
                probs, _ = net.problems(row['geometry'])
                out['quality'][e][p['id']] = dict(net.info)
                ref = eta_reference.reference_seconds(row['geometry'], ref_index)
                if ref:
                    out['quality'][e][p['id']]['ref_s'] = round(ref, 1)
                if probs:
                    out['rules'][e][p['id']] = probs
    if 'drivemate' in data:
        for p in pairs:
            dm = data['drivemate']['rows'].get(p['id'])
            exp, refs, _ = ladder.expected_for(p['id'], data, 'drivemate', out['rules'], out['quality'])
            ref = exp or (refs[0] if refs else None)
            if not (dm and dm.get('ok') and ref):
                continue
            s, _ = ladder.similarity(dm['geometry'], data[ref]['rows'][p['id']]['geometry'])
            if s >= ladder.SAME_ROAD:
                continue
            seq_dm = [x[0] for x in net.match(dm['geometry'])[0]]
            seq_ref = [x[0] for x in net.match(data[ref]['rows'][p['id']]['geometry'])[0]]
            out['differences'][p['id']] = {
                'expected_engine': ref, 'same_road': round(s, 3),
                'drivemate_m': dm['distance_m'], 'expected_m': data[ref]['rows'][p['id']]['distance_m'],
                'drivemate_s': dm['duration_s'], 'expected_s': data[ref]['rows'][p['id']]['duration_s'],
                'only_drivemate': road_mix(net, seq_dm, seq_ref), 'only_expected': road_mix(net, seq_ref, seq_dm)}
    return out


def fmt_tags(t):
    return ', '.join(f'{k}={v}' for k, v in t.items())


def to_markdown(d, rung):
    out = [f'# Rung {rung} diagnosis: rule breaks and road differences', '']
    for e, pairs in d['rules'].items():
        n = sum(len(v) for v in pairs.values())
        out.append(f'## {e}: {n} rule break(s)')
        for pid, probs in pairs.items():
            for x in probs:
                extra = {k: v for k, v in x.items() if k not in ('kind', 'at')}
                out.append(f"- `{pid}` **{x['kind']}** at {x['at']}: "
                           + ', '.join(f'{k}={fmt_tags(v) if isinstance(v, dict) else v}' for k, v in extra.items()))
        out.append('')
    out.append('## DriveMate roads that differ from the expected route')
    for pid, x in d['differences'].items():
        out.append(f"- `{pid}` vs {x['expected_engine']}: same road {100 * x['same_road']:.0f} %, "
                   f"{x['drivemate_m']:.0f} m / {x['drivemate_s']:.0f} s vs {x['expected_m']:.0f} m / "
                   f"{x['expected_s']:.0f} s")
        for w in x['only_drivemate']:
            out.append(f"  - only DriveMate: way {w['way']} ({fmt_tags(w['tags'])})")
        for w in x['only_expected']:
            out.append(f"  - only expected: way {w['way']} ({fmt_tags(w['tags'])})")
    return '\n'.join(out)



def reference_index(pbf):
    """Free-flow reference index (eta_reference.py) read with pyosmium, so no osmium command line is needed."""
    idx = eta_reference.WaysIndex()

    class Handler(osmium.SimpleHandler):
        def node(self, n):
            kind = eta_reference.node_kind({t.k: t.v for t in n.tags})
            if kind:
                idx.add_node(n.location.lat, n.location.lon, kind)

        def way(self, w):
            tags = {t.k: t.v for t in w.tags}
            if tags.get('highway') in eta_reference.ROUTABLE:
                try:
                    idx.add_way([(n.lat, n.lon) for n in w.nodes], tags)
                except osmium.InvalidLocationError:
                    pass
    Handler().apply_file(str(pbf), locations=True)
    return idx


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument('pbf')
    ap.add_argument('results')
    ap.add_argument('rung', type=int)
    ap.add_argument('--md')
    ap.add_argument('--json')
    a = ap.parse_args(argv)
    d = run(a.pbf, a.results, a.rung)
    md = to_markdown(d, a.rung)
    if a.md:
        Path(a.md).write_text(md + '\n', encoding='utf-8')
    if a.json:
        Path(a.json).write_text(json.dumps(d, indent=1) + '\n', encoding='utf-8')
    print(md)
    return 0


if __name__ == '__main__':
    sys.exit(main())
