#!/usr/bin/env python3
"""run_reroute.py ENGINE FAULTS.json OUT.json [BASE_URL]

For every wrong-turn fault ask one engine for a route from the fault position to the pair's destination,
passing the driver's heading to every engine that supports it (OSRM bearings=, Valhalla locations[].heading,
GraphHopper heading=). Writes reroute_<engine>.json = {"engine", "version", "rows": [...]}, one row per fault:
  id, pair, ok, error, ms (client round trip of the reroute query), new_distance_m, new_duration_s,
  base_duration_s, base_distance_m, detour_pct.

detour_pct, the same for every engine: 100 * (new_duration_s / base_duration_s - 1), where
  new_duration_s  = the engine's route fault position -> destination (with heading),
  base_duration_s = the SAME engine's route from the fault's junction (the last on-route point before the
                    wrong turn) -> destination, no heading.
So it is the extra driving time the wrong turn costs relative to what the same engine says the driver still had
to do at the junction. It contains the 80-150 m driven down the wrong road, the way back (or the loop round)
and any difference in how the engine treats the start heading. It is a ratio of the engine's own times, so
engine speed models and base-map differences cancel to first order; 0 would be a perfect recovery with no
cost, which is impossible because the car has already left the junction. The raw new/base numbers are kept so
other definitions can be computed. Only derived metrics are stored, no route geometry (LEGAL.md rule 3)."""
import json
import sys
import time
import urllib.error

from reroute_adapters import ENGINES


def timed_query(engine, o, d, heading):
    t = time.perf_counter()
    try:
        dist, dur = engine.route(o, d, heading)
        r = {'ok': True, 'error': '', 'distance_m': dist, 'duration_s': dur}
    except (urllib.error.URLError, ValueError, KeyError, IndexError, OSError) as exc:
        r = {'ok': False, 'error': str(exc)[:120]}
    r['ms'] = round((time.perf_counter() - t) * 1000, 2)
    return r


def detour_pct(new_s, base_s):
    if new_s is None or not base_s or base_s <= 0:
        return None
    return round(100.0 * (new_s / base_s - 1.0), 2)


def run(engine, faults):
    rows = []
    for f in faults:
        d = f['dest']
        base = timed_query(engine, f['junction'], d, None)
        new = timed_query(engine, f['position'], d, f['heading'])
        row = {'id': f['id'], 'pair': f['pair'], 'ok': new['ok'], 'error': new['error'], 'ms': new['ms']}
        if new['ok']:
            row['new_distance_m'] = round(new['distance_m'], 1)
            row['new_duration_s'] = round(new['duration_s'], 1)
        if base['ok']:
            row['base_distance_m'] = round(base['distance_m'], 1)
            row['base_duration_s'] = round(base['duration_s'], 1)
        else:
            row['base_error'] = base['error']
        row['detour_pct'] = detour_pct(row.get('new_duration_s'), row.get('base_duration_s'))
        row['heading_used'] = True
        rows.append(row)
    return rows


def main():
    name, faults_path, out = sys.argv[1:4]
    engine = ENGINES[name](*sys.argv[4:5])
    faults = json.load(open(faults_path))
    timed_query(engine, faults[0]['position'], faults[0]['dest'], faults[0]['heading'])  # warm-up, not recorded
    rows = run(engine, faults)
    json.dump({'engine': name, 'version': engine.version(), 'faults': len(rows),
               'ok': sum(1 for r in rows if r['ok']), 'rows': rows}, open(out, 'w'))
    print(f'{name}: {sum(1 for r in rows if r["ok"])}/{len(rows)} reroutes')


if __name__ == '__main__':
    main()
