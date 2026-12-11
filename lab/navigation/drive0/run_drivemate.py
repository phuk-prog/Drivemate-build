#!/usr/bin/env python3
"""DriveMate half of drive0 (the JVM test app/src/test/java/com/drivemate/app/NavLabDrive0Test.java does the engine work).

  run_drivemate.py fixes  SCENARIO.json ROUTE.json FIXES.json       the GPS conditions for DriveMate's own route
  run_drivemate.py score  SCENARIO.json ROUTE.json FIXES.json TRACKS.json OUT_DIR
                                                                      score what the JVM replay answered

ROUTE.json is drive0_drivemate_route.json (route + timing runs written by NavLabDrive0Test.routeAndTime), TRACKS.json
is drive0_drivemate_tracks.json (one record per delivered fix written by NavLabDrive0Test.replayFixes)."""
import json
import sys
from collections import Counter
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import metrics  # noqa: E402
import sim  # noqa: E402
from analyze import geo_turns  # noqa: E402
from run_external import stats  # noqa: E402


def load(path):
    return json.loads(Path(path).read_text(encoding='utf-8'))


def make_fixes(scenario, route):
    return {c: sim.make_drive(route['route_geometry'], c, scenario['seed']) for c in sim.CONDITIONS}


def runs(rows):
    """Number of separate runs of consecutive True values."""
    n, prev = 0, False
    for v in rows:
        if v and not prev:
            n += 1
        prev = v
    return n


def score(scenario, route, drives, tracks):
    geometry = route['route_geometry']
    g = geo_turns(geometry)
    result = {'engine': 'drivemate', 'version': route['version'], 'objective': route['objective'],
              'matching': 'NavigationMatch + ReroutePolicy + WeakFixHold, fed exactly as GoldenDriveReplayTest does; '
                          'position = the route point at the matched along-route distance; a fix counts as answered '
                          'when it is a confident match or WeakFixHold keeps the guidance on screen',
              'pair': route['pair'],
              'route': {'distance_m': route['distance_m'], 'duration_s': route['duration_s'], 'geo_turns': g,
                        'geo_turns_total': sum(g.values()), 'points': len(geometry), 'steps': None},
              'speed': {'plan_geometry_only_ms': stats(route['runs_ms']), 'cold_first_plan_ms': route['cold_ms'],
                        'http_overhead_ms': None, 'in_process': True}}
    conds, trk = {}, {}
    for c in sim.CONDITIONS:
        rows = {r['i']: r for r in tracks[c]}
        answers = {}
        for f in drives[c]['fixes']:
            if not f['delivered']:
                continue
            r = rows[f['i']]
            answers[f['i']] = ({'lat': r['lat'], 'lon': r['lon'], 'confident': r['confident'], 'held': r['held']}
                               if r['answered'] else None)
        m = metrics.score(geometry, drives[c], answers)
        ordered = [rows[i] for i in sorted(rows)]
        m['drivemate'] = {
            'confident_fixes': sum(1 for r in ordered if r['confident']),
            'held_fixes': sum(1 for r in ordered if r['held']),
            'off_route_fixes': sum(1 for r in ordered if r['off_route']),
            'lost_match_fixes': sum(1 for r in ordered if r['lost_match']),
            'off_route_episodes': runs([r['off_route'] or r['lost_match'] for r in ordered]),
            'reroute_requests': sum(1 for r in ordered if r['reroute_request']),
            'first_reroute_request_fix': next((r['i'] for r in ordered if r['reroute_request']), None),
            'reacquisitions': sum(1 for r in ordered if r['reacquired']),
            'reasons': dict(Counter(r['reason'] for r in ordered))}
        m.update(error='', description=sim.DESCRIPTION[c])
        conds[c] = m
        trk[c] = [{'i': f['i'], 'err': (round(metrics.score_one(drives[c], f, answers), 1) if answers.get(f['i']) else None)}
                  for f in drives[c]['fixes'] if f['delivered']]
        print(f'drivemate {c}: answered {m["answered"]}/{m["fixes_delivered"]} p50 {m["err_p50_m"]} p95 {m["err_p95_m"]} '
              f'max {m["err_max_m"]} reroutes {m["drivemate"]["reroute_requests"]}', flush=True)
    result.update(conditions=conds, tracks=trk, route_geometry=geometry,
                  length_m=round(sim.Path(geometry).length, 1))
    return result


def main():
    mode = sys.argv[1]
    if mode == 'fixes':
        scenario, route = load(sys.argv[2]), load(sys.argv[3])
        Path(sys.argv[4]).write_text(json.dumps(make_fixes(scenario, route)), encoding='utf-8')
    elif mode == 'score':
        scenario, route, drives, tracks = (load(p) for p in sys.argv[2:6])
        out = Path(sys.argv[6])
        out.mkdir(parents=True, exist_ok=True)
        (out / 'drive0_drivemate.json').write_text(json.dumps(score(scenario, route, drives, tracks)), encoding='utf-8')
    else:
        raise SystemExit(__doc__)


if __name__ == '__main__':
    main()
