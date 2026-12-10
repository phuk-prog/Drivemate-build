#!/usr/bin/env python3
"""Deterministic start/end pairs on drivable roads of one OSM extract.

  pairs.py data/gm.osm.pbf > pairs.json

Points are vertices of real drivable OSM ways, so every engine is asked about places that exist on the same data.
Two sets: 'stockport' (inside DriveMate's regional pack area) and 'gm' (all of Greater Manchester), each with
short, medium and long pairs by straight-line distance. Requires osmium-tool."""
import json
import math
import random
import subprocess
import sys
import tempfile
from pathlib import Path

SEED = 20261210
PER_BAND = 50
HIGHWAYS = ('motorway,motorway_link,trunk,trunk_link,primary,primary_link,secondary,secondary_link,'
            'tertiary,tertiary_link,unclassified,residential,living_street')
# south, west, north, east
SETS = {
    'stockport': {'bbox': (53.33, -2.23, 53.44, -2.03),
                  'bands': {'short': (500, 2000), 'medium': (2000, 6000), 'long': (6000, 14000)}},
    'gm': {'bbox': (53.33, -2.73, 53.72, -1.91),
           'bands': {'short': (500, 2000), 'medium': (2000, 8000), 'long': (8000, 40000)}},
    # The area DriveMate's Stockport pack covers (manifest bbox -2.245,53.365,-2.135,53.425). Added last so the
    # pairs of the other sets stay exactly as they were.
    'pack': {'bbox': (53.365, -2.245, 53.425, -2.135),
             'bands': {'short': (500, 2000), 'medium': (2000, 4000), 'long': (4000, 7000)}},
}


def haversine(a, b):
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 2 * 6371000 * math.asin(math.sqrt(h))


def road_vertices(pbf):
    with tempfile.TemporaryDirectory() as tmp:
        roads, seq = Path(tmp, 'roads.pbf'), Path(tmp, 'roads.geojsonseq')
        subprocess.run(['osmium', 'tags-filter', str(pbf), f'w/highway={HIGHWAYS}', '-o', str(roads), '--overwrite'],
                       check=True, capture_output=True)
        subprocess.run(['osmium', 'export', str(roads), '-f', 'geojsonseq', '-o', str(seq), '--overwrite'],
                       check=True, capture_output=True)
        pts = []
        for line in seq.read_text(encoding='utf-8').splitlines():
            line = line.strip('\x1e \t')
            if not line:
                continue
            geom = json.loads(line).get('geometry') or {}
            if geom.get('type') == 'LineString':
                pts += [(round(lat, 6), round(lon, 6)) for lon, lat in geom['coordinates']]
    return sorted(set(pts))


def build(pts):
    rng = random.Random(SEED)
    out = []
    for name, spec in SETS.items():
        s, w, n, e = spec['bbox']
        inside = [p for p in pts if s <= p[0] <= n and w <= p[1] <= e]
        if len(inside) < 1000:
            raise SystemExit(f'too few road points in {name}: {len(inside)}')
        for band, (lo, hi) in spec['bands'].items():
            got, tries, seen = 0, 0, set()
            while got < PER_BAND and tries < 400000:
                tries += 1
                a, b = rng.choice(inside), rng.choice(inside)
                d = haversine(a, b)
                if lo <= d < hi and (a, b) not in seen:
                    seen.add((a, b))
                    out.append({'id': f'{name}-{band}-{got:02d}', 'set': name, 'band': band,
                                'o': list(a), 'd': list(b), 'crow_m': round(d)})
                    got += 1
            if got < PER_BAND:
                raise SystemExit(f'could not fill {name}/{band}: {got}')
    return out


def main():
    json.dump(build(road_vertices(sys.argv[1])), sys.stdout, indent=0)
    print()


if __name__ == '__main__':
    main()
