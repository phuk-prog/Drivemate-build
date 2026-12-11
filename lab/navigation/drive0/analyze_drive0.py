#!/usr/bin/env python3
"""analyze_drive0.py RESULTS_DIR OUT.md [SCENARIO.json]: the drive0 report from drive0_<engine>.json files.

Derived metrics only (see ../LEGAL.md): route shapes are read to measure overlap and are never written out.
Map data: (c) OpenStreetMap contributors (ODbL)."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import sim  # noqa: E402
from analyze import similarity  # noqa: E402

ORDER = ['osrm', 'valhalla', 'graphhopper', 'drivemate']
NAMES = {'osrm': 'OSRM', 'valhalla': 'Valhalla', 'graphhopper': 'GraphHopper', 'drivemate': 'DriveMate'}

CAVEATS = [
    'Routing speed: the external engines are timed over localhost HTTP (the lab adapter: new connection, JSON '
    'parsing, full turn-by-turn instructions; and a geometry-only variant). DriveMate runs in process in a JVM unit '
    'test over the real pack with every tile already in memory. The two are NOT comparable: the "minus overhead" '
    'column removes only the HTTP round trip (measured with /nearest, /status, /info), not JSON parsing or the '
    'instruction building, and the JVM numbers are on a CI VM, not a phone. DriveMate on a phone would be slower.',
    'One pair, one drive, one seed: this is an illustration of behaviour, not a statistic. A 1-2 s difference or one '
    'extra event means little.',
    'Each engine drives and is tracked on ITS OWN route, so truth differs slightly per engine (the routes are 1.5-1.6 km). '
    'Events are placed at the same fractions of each route, not at the same street.',
    'The matchers are not the same kind of product. OSRM, Valhalla and GraphHopper are offline, whole-trace map '
    'matchers (they see all fixes, including later ones, before answering). DriveMate\'s tracker is an online, '
    'route-following filter that answers fix by fix and also uses speed and bearing, which the external calls '
    'here do not receive. Whole-trace matchers have an advantage in accuracy and a disadvantage in latency; '
    'none of them was tuned per condition.',
    'External settings are one fixed choice for all conditions: OSRM radiuses 50 m, Valhalla search_radius 50 m and '
    'gps_accuracy = the accuracy the simulated phone reports, GraphHopper gps_accuracy likewise. Other settings '
    'would change the results.',
    'Position error for the external engines is the distance between the snapped point the matcher returns for a '
    'fix and the car\'s true position at that second (GraphHopper does not return one point per fix: its output '
    'points are aligned to the fixes by minimum distance, and fixes it drops count as no answer). For DriveMate '
    'it is the route point at the along-route distance of the matcher; a fix counts as answered when the match is '
    'confident or WeakFixHold keeps guidance on screen. The stale-fix condition compares the engine to the true '
    'moving car, so every engine that trusts the frozen fix shows an error that grows to about 60 m.',
    'GPS noise is gaussian per axis (sigma 5 m, 15 m). Conditions C3-C6 use otherwise exact positions, so each '
    'effect is seen alone.']


def load(directory):
    out = {}
    for e in ORDER:
        p = Path(directory) / f'drive0_{e}.json'
        if p.exists():
            out[e] = json.loads(p.read_text(encoding='utf-8'))
    return out


def fmt(v, nd=1, none='-'):
    return none if v is None else (f'{v:.{nd}f}' if isinstance(v, float) else str(v))


def table(header, rows, left=1):
    lines = ['| ' + ' | '.join(header) + ' |',
             '|' + '|'.join('---' if k < left else '---:' for k in range(len(header))) + '|']
    lines += ['| ' + ' | '.join(str(c) for c in r) + ' |' for r in rows]
    return lines


def recovery(m):
    ev = m.get('event')
    if not ev:
        return '-'
    if not ev.get('recovered'):
        return 'never'
    return f"{ev['recovery_s']} s / {fmt(ev['recovery_m'], 0)} m"


def events(m, engine):
    if engine == 'drivemate':
        d = m['drivemate']
        return f"{d['reroute_requests']} reroute, {d['off_route_fixes']} off-route fixes"
    return f"{m['off_planned_events']} (max {fmt(m['off_planned_max_m'])} m)"


def build(data, scenario=None, today=''):
    engines = [e for e in ORDER if e in data]
    L = ['# drive0: one short simulated drive, four engines', '',
         'Map data: (c) OpenStreetMap contributors (ODbL), Greater Manchester extract (Geofabrik), identical for every '
         'engine. Derived metrics only, no route geometry (see LEGAL.md).', '']
    if scenario:
        p = scenario['pair']
        L += [f"Pair `{p['id']}` (set `{p['set']}`, straight line {p['crow_m']} m), chosen by the rule: "
              f"{scenario['selection']['rule']}. Virtual car at {scenario['speed_mps']} m/s, one fix per second, seed "
              f"{scenario['seed']}. Report date {today}.", '']
    L += ['## What each engine did', '']
    L += table(['Engine', 'Version', 'Objective as run', 'Tracking call'],
               [[NAMES[e], data[e]['version'] or '-', data[e]['objective'], data[e]['matching']] for e in engines], left=4)
    L += ['', '## Routing speed (ms, same pair planned 50 times after a warm-up)', '']
    rows = []
    for e in engines:
        s = data[e]['speed']
        if e == 'drivemate':
            continue
        p, g, o = s['plan_with_instructions_ms'], s['plan_geometry_only_ms'], s['http_overhead_ms']
        rows.append([NAMES[e] + ' (HTTP, localhost)', f"{p['p50']} / {p['p95']} / {p['min']} / {p['max']}",
                     f"{o['p50']}", f"{s['plan_minus_overhead_p50_ms']}",
                     f"{g['p50']} / {g['p95']} / {g['min']} / {g['max']}", f"{s['geometry_minus_overhead_p50_ms']}"])
    if 'drivemate' in data:
        g = data['drivemate']['speed']['plan_geometry_only_ms']
        rows.append(['DriveMate (in process, JVM test)', 'no instructions', 'none (in process)', 'n/a',
                     f"{g['p50']} / {g['p95']} / {g['min']} / {g['max']}", 'n/a'])
    L += table(['Engine', 'As lab adapter, with instructions: p50 / p95 / min / max', 'HTTP overhead p50 (trivial call)',
                'Minus overhead p50', 'Geometry only: p50 / p95 / min / max', 'Minus overhead p50'], rows)
    if 'drivemate' in data:
        L += ['', f"DriveMate's first plan after the tiles were in memory: {data['drivemate']['speed']['cold_first_plan_ms']} ms."]
    fastest = sorted(((data[e]['speed']['plan_geometry_only_ms']['p50'] - (data[e]['speed']['http_overhead_ms'] or {'p50': 0})['p50'], e)
                      for e in engines))
    L += ['', 'Geometry-only planning p50 minus HTTP overhead, quickest first (NOT comparable with DriveMate, see caveats): '
          + ', '.join(f'{NAMES[e]} {v:.1f} ms' for v, e in fastest) + '.', '']
    L += ['## Route choice', '']
    rows = []
    for e in engines:
        r = data[e]['route']
        rows.append([NAMES[e], fmt(r['distance_m'], 0), fmt(r['duration_s'], 0), r['geo_turns_total'],
                     f"{r['geo_turns']['left']}/{r['geo_turns']['right']}/{r['geo_turns']['uturn']}",
                     '-' if r.get('steps') is None else f"{r['left']}/{r['right']}/{r['straight']}/{r['uturn']}"])
    L += table(['Engine', 'Distance m', 'Duration s (own model)', 'Turns (geometric)', 'L/R/U (geometric)',
                'L/R/straight/U (engine instructions)'], rows)
    short = min(engines, key=lambda e: data[e]['route']['distance_m'])
    quick = min(engines, key=lambda e: data[e]['route']['duration_s'])
    ties = [NAMES[e] for e in engines if abs(data[e]['route']['distance_m'] - data[short]['route']['distance_m']) < 1]
    L += ['', f"Shortest by distance: {', '.join(ties)}. Quickest by the engine's own duration: {NAMES[quick]} "
          f"({fmt(data[quick]['route']['duration_s'], 0)} s); the durations come from each engine's own speed model and "
          'are not a common yardstick.', '', 'Road overlap (share of each route within about 45 m of the other, both directions averaged):', '']
    rows = []
    for i, a in enumerate(engines):
        for b in engines[i + 1:]:
            rows.append([f'{NAMES[a]} vs {NAMES[b]}', f"{similarity(data[a]['route_geometry'], data[b]['route_geometry']):.1%}"])
    L += table(['Pair', 'Overlap'], rows)
    L += ['', '## Position tracking under GPS problems', '',
          'Error is against the true position of the virtual car in the same second. Recovery = seconds/metres from '
          'the end of the event until 3 answered fixes in a row are within 15 m. "Off planned" = matched position more '
          'than 30 m from the engine\'s own route for 3+ fixes (DriveMate: reroute requests and off-route fixes of its '
          'own policy). Teleports = backward step over 30 m or forward step over 60 m beyond travel between answers.', '']
    for c in sim.CONDITIONS:
        L += [f'### {c}: {sim.DESCRIPTION[c]}', '']
        rows = []
        for e in engines:
            m = data[e]['conditions'][c]
            ev = m.get('event')
            extra = ''
            if ev and ev['kind'] in ('jump', 'stale'):
                extra = f" wrong {ev['wrong_in_event']}/{ev['fixes_in_event']} in event;"
            rows.append([NAMES[e], f"{m['answered']}/{m['fixes_delivered']} ({m['answered_share']:.0%})",
                         fmt(m['err_p50_m']), fmt(m['err_p95_m']), fmt(m['err_max_m']),
                         (recovery(m) + (f';{extra}' if extra else '')) if ev else '-', events(m, e),
                         f"{m['backward_jumps']}/{m['forward_teleports']}",
                         '-' if e == 'drivemate' else fmt(m.get('match_ms'), 0),
                         m['error'][:80] if m['error'] else ''])
        L += table(['Engine', 'Answered', 'Err p50 m', 'p95', 'max', 'Recovery', 'Off planned / reroute',
                    'Back/forward jumps', 'Match call ms', 'Engine error'], rows)
        L.append('')
    L += ['## Things that stood out', '']
    notes = []
    for e in engines:
        for c in sim.CONDITIONS:
            m = data[e]['conditions'][c]
            ev = m.get('event')
            if not m['error'] and m['answered_share'] is not None and m['answered_share'] < 0.9 and e != 'drivemate':
                notes.append(f"- {NAMES[e]} {c}: returned a position for only {m['answered_share']:.0%} of the fixes "
                             "(the matcher drops fixes it judges redundant or unmatchable).")
            if m['error']:
                notes.append(f"- {NAMES[e]} {c}: the matcher failed for the whole trace ({m['error'][:100]}).")
            if ev and not ev.get('recovered'):
                notes.append(f"- {NAMES[e]} {c}: never got back within 15 m after the event.")
            if m['forward_teleports'] or m['backward_jumps']:
                notes.append(f"- {NAMES[e]} {c}: position jumped along the route (back {m['backward_jumps']}, "
                             f"forward {m['forward_teleports']}).")
            if e == 'drivemate' and m['drivemate']['reroute_requests']:
                notes.append(f"- DriveMate {c}: its own policy asked for {m['drivemate']['reroute_requests']} reroute(s) "
                             f"although the car never left the route (first at fix {m['drivemate']['first_reroute_request_fix']}).")
            elif e != 'drivemate' and m['off_planned_events']:
                notes.append(f"- {NAMES[e]} {c}: the matched path left its own planned route {m['off_planned_events']} time(s) "
                             f"(up to {fmt(m['off_planned_max_m'])} m).")
    L += notes or ['- none found by the automatic checks.']
    L += ['', '## Caveats', ''] + [f'- {c}' for c in CAVEATS] + ['']
    return '\n'.join(L)


def main():
    data = load(sys.argv[1])
    scenario = json.loads(Path(sys.argv[3]).read_text(encoding='utf-8')) if len(sys.argv) > 3 else None
    today = sys.argv[4] if len(sys.argv) > 4 else ''
    text = build(data, scenario, today)
    Path(sys.argv[2]).write_text(text, encoding='utf-8')
    print(text)


if __name__ == '__main__':
    main()
