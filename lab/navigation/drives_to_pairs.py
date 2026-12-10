#!/usr/bin/env python3
"""Turn recorded drives into start/end pairs with the real elapsed time, for the engine comparison.

  drives_to_pairs.py [--trim-m 300] TRACE.csv [TRACE2.csv ...] > drive_pairs.json

Reads the CSV that Settings > Record my drive writes (FIX rows: seconds,kind,lat,lon,accuracy_m,speed_mps,...).
PRIVACY: a drive shows where you live and work. The first and last --trim-m metres of the GPS path are cut off so
the start and end are not at a doorstep, but the route in between is still real. Do not put these files in a
public repository unless the owner has looked at them and agreed."""
import csv
import json
import math
import sys
from pathlib import Path


def haversine(a, b):
    la1, lo1, la2, lo2 = map(math.radians, (a[0], a[1], b[0], b[1]))
    h = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 2 * 6371000 * math.asin(math.sqrt(h))


def fixes(path):
    out = []
    with open(path, newline='', encoding='utf-8') as fh:
        for row in csv.DictReader(l for l in fh if not l.startswith('#')):
            if row.get('kind') != 'FIX':
                continue
            try:
                t, lat, lon = float(row['seconds']), float(row['lat']), float(row['lon'])
                acc = float(row.get('accuracy_m') or 0)
                spd = float(row.get('speed_mps') or 0)
            except (TypeError, ValueError):
                continue
            if acc <= 30:
                out.append((t, lat, lon, spd))
    return out


def trim(fx, metres):
    """Drop fixes until the path is `metres` long from each end."""
    def cut(seq):
        run = 0.0
        for k in range(1, len(seq)):
            run += haversine(seq[k - 1][1:3], seq[k][1:3])
            if run >= metres:
                return seq[k:]
        return []
    return list(reversed(cut(list(reversed(cut(fx))))))


def to_pair(path, trim_m):
    fx = trim(fixes(path), trim_m) if trim_m else fixes(path)
    if len(fx) < 10:
        return None
    path_m = sum(haversine(a[1:3], b[1:3]) for a, b in zip(fx, fx[1:]))
    moving = sum(b[0] - a[0] for a, b in zip(fx, fx[1:]) if b[3] >= 0.5 and b[0] - a[0] < 30)
    o, d = list(fx[0][1:3]), list(fx[-1][1:3])
    return {'id': f'drive-{Path(path).stem}', 'set': 'drive', 'band': 'real', 'o': o, 'd': d,
            'crow_m': round(haversine(o, d)), 'actual_s': round(fx[-1][0] - fx[0][0], 1),
            'moving_s': round(moving, 1), 'actual_m': round(path_m)}


def main():
    args = sys.argv[1:]
    trim_m = 300.0
    if args and args[0] == '--trim-m':
        trim_m, args = float(args[1]), args[2:]
    pairs = [p for p in (to_pair(a, trim_m) for a in args) if p]
    json.dump(pairs, sys.stdout, indent=1)
    print()


if __name__ == '__main__':
    main()
