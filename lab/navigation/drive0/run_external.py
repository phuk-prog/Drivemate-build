#!/usr/bin/env python3
"""run_external.py ENGINE SCENARIO.json OUT_DIR [BASE_URL]: drive0 for one external engine (osrm, valhalla, graphhopper).

1. plan the scenario pair 50 times after a warm-up (the adapter the lab uses, and a geometry-only query), and the
   trivial HTTP call of the same engine 50 times, so the round-trip overhead can be subtracted;
2. drive the engine's OWN route with the virtual car under seven GPS conditions (sim.py);
3. send the fixes to the engine's map matcher, score the answers against the true position (metrics.py);
4. write OUT_DIR/drive0_ENGINE.json (derived metrics, plus the route shape for the overlap analysis; artifact only).
Everything is on localhost. Map data: (c) OpenStreetMap contributors."""
import json
import math
import statistics as st
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import adapters  # noqa: E402
import metrics  # noqa: E402
import sim  # noqa: E402
from analyze import geo_turns  # noqa: E402

RUNS, WARMUP = 50, 5
EPOCH = 1_700_000_000
SEARCH_RADIUS_M = 50

TRIVIAL = {'osrm': '/nearest/v1/driving/-2.15,53.4', 'valhalla': '/status', 'graphhopper': '/info'}
OBJECTIVE = {
    'osrm': 'GET /route/v1/driving, no options: profile car.lua, fastest (duration) route, MLD algorithm',
    'valhalla': 'POST /route costing auto, defaults (fastest, not shortest)',
    'graphhopper': 'GET /route profile=car, CH enabled, config-example (default custom model: fastest)'}
MATCHING = {
    'osrm': f'GET /match/v1/driving: polyline6 coordinates, timestamps, radiuses={SEARCH_RADIUS_M} for every fix, '
            'overview=false, gaps=split (default); osrm-routed started with --max-matching-size 1000 (the default 100 is shorter than this drive)',
    'valhalla': f'POST /trace_attributes shape_match=map_snap, use_timestamps, trace_options search_radius='
                f'{SEARCH_RADIUS_M}, gps_accuracy = the accuracy the phone reports, other options default',
    'graphhopper': 'POST /match (GPX track with timestamps) profile=car, type=extended_json, gps_accuracy = the '
                   'accuracy the phone reports; profile car is matched without CH'}


def http(url, body=None, content_type='application/json', timeout=120):
    data = None if body is None else (body if isinstance(body, bytes) else json.dumps(body).encode())
    req = urllib.request.Request(url, data, {'Content-Type': content_type} if data is not None else {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as exc:
        text = exc.read().decode('utf-8', 'replace')[:300]
        raise RuntimeError(f'HTTP {exc.code}: {text}') from None


def stats(values):
    v = sorted(values)
    return {'n': len(v), 'p50': round(metrics.pct(v, 50), 2), 'p95': round(metrics.pct(v, 95), 2),
            'min': round(v[0], 2), 'max': round(v[-1], 2), 'mean': round(st.mean(v), 2)}


def timeit(fn, runs=RUNS, warmup=WARMUP):
    for _ in range(warmup):
        fn()
    out = []
    for _ in range(runs):
        t = time.perf_counter()
        fn()
        out.append((time.perf_counter() - t) * 1000)
    return out


def geometry_only(engine, base, o, d):
    """The same plan as the lab adapter but without turn-by-turn instructions (the DriveMate raw engine has none)."""
    if engine == 'osrm':
        return http(f'{base}/route/v1/driving/{o[1]},{o[0]};{d[1]},{d[0]}?overview=full&geometries=geojson&steps=false')
    if engine == 'valhalla':
        return http(f'{base}/route', {'locations': [{'lat': o[0], 'lon': o[1]}, {'lat': d[0], 'lon': d[1]}],
                                      'costing': 'auto', 'directions_type': 'none'})
    return http(f'{base}/route?point={o[0]},{o[1]}&point={d[0]},{d[1]}&profile=car&instructions=false'
                '&points_encoded=false')


# ---- map matchers: each returns {fix index: None | {'lat','lon'}} for the delivered fixes -------------------------

def match_osrm(base, fixes):
    pts = [(f['lat'], f['lon']) for f in fixes]
    url = (f'{base}/match/v1/driving/polyline6({sim.encode_polyline(pts)})?overview=false&steps=false'
           f'&timestamps={";".join(str(EPOCH + f["t"]) for f in fixes)}'
           f'&radiuses={";".join(str(SEARCH_RADIUS_M) for _ in fixes)}')
    data = http(url)
    if data.get('code') != 'Ok':
        raise RuntimeError(f"osrm match {data.get('code')}: {data.get('message', '')}")
    out = {}
    for f, tp in zip(fixes, data['tracepoints']):
        out[f['i']] = {'lat': tp['location'][1], 'lon': tp['location'][0]} if tp else None
    return out


def match_valhalla(base, fixes):
    acc = fixes[0]['accuracy']
    body = {'shape': [{'lat': f['lat'], 'lon': f['lon'], 'time': EPOCH + f['t']} for f in fixes], 'costing': 'auto',
            'shape_match': 'map_snap', 'use_timestamps': True,
            'trace_options': {'search_radius': SEARCH_RADIUS_M, 'gps_accuracy': acc}}
    data = http(f'{base}/trace_attributes', body)
    mp = data.get('matched_points') or []
    if len(mp) != len(fixes):
        raise RuntimeError(f'valhalla returned {len(mp)} matched points for {len(fixes)} fixes')
    out = {}
    for f, m in zip(fixes, mp):
        ok = m.get('type') in ('matched', 'interpolated') and 'lat' in m and 'lon' in m
        out[f['i']] = {'lat': m['lat'], 'lon': m['lon'], 'type': m.get('type')} if ok else None
    return out


def gpx(fixes):
    def iso(t):
        return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime(EPOCH + t))
    pts = ''.join(f'<trkpt lat="{f["lat"]}" lon="{f["lon"]}"><time>{iso(f["t"])}</time></trkpt>' for f in fixes)
    return (f'<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="drive0" '
            f'xmlns="http://www.topografix.com/GPX/1/1"><trk><name>drive0</name><trkseg>{pts}</trkseg></trk></gpx>').encode()


def align(fixes, wpts):
    """Monotone one-to-one assignment of matcher output points to the fixes they came from: minimum total distance.
    GraphHopper drops fixes closer than 2 x gps_accuracy to the previous one, so output has fewer points than input."""
    n, m = len(fixes), len(wpts)
    if m > n:
        raise RuntimeError(f'{m} matched points for {n} fixes')
    fx = [sim.to_xy(f['lat'], f['lon']) for f in fixes]
    wx = [sim.to_xy(w[1], w[0]) for w in wpts]
    inf = float('inf')
    cost = [[math.hypot(fx[j][0] - wx[k][0], fx[j][1] - wx[k][1]) for j in range(n)] for k in range(m)]
    best = [[inf] * (n + 1) for _ in range(m + 1)]
    take = [[False] * (n + 1) for _ in range(m + 1)]
    for j in range(n + 1):
        best[0][j] = 0.0
    for k in range(1, m + 1):
        for j in range(k, n + 1):
            skip = best[k][j - 1] if j - 1 >= k else inf
            use = best[k - 1][j - 1] + cost[k - 1][j - 1]
            if use <= skip:
                best[k][j], take[k][j] = use, True
            else:
                best[k][j] = skip
    j, assign = n, {}
    for k in range(m, 0, -1):
        while not take[k][j]:
            j -= 1
        assign[j - 1] = k - 1
        j -= 1
    return assign


def match_graphhopper(base, fixes):
    acc = fixes[0]['accuracy']
    data = http(f'{base}/match?profile=car&type=extended_json&points_encoded=false&gps_accuracy={acc}',
                gpx(fixes), content_type='application/gpx+xml')
    wpts = []
    for entry in data['diary']['entries']:
        for link in entry['links']:
            for w in link.get('wpts', []):
                p = (w['x'], w['y'])
                if not wpts or wpts[-1] != p:
                    wpts.append(p)
    assign = align(fixes, wpts)
    out = {f['i']: None for f in fixes}
    for j, k in assign.items():
        out[fixes[j]['i']] = {'lat': wpts[k][1], 'lon': wpts[k][0]}
    return out


MATCHERS = {'osrm': match_osrm, 'valhalla': match_valhalla, 'graphhopper': match_graphhopper}


def route_summary(adapter, o, d):
    r = adapter.route(o, d)
    g = geo_turns(r['geometry'])
    keep = ('distance_m', 'duration_s', 'steps', 'left', 'right', 'straight', 'uturn', 'roundabouts', 'ramps',
            'named_steps')
    s = {k: r[k] for k in keep}
    s['geo_turns'] = g
    s['geo_turns_total'] = sum(g.values())
    s['points'] = len(r['geometry'])
    return r, s


def main():
    engine, scenario_path, out_dir = sys.argv[1:4]
    scenario = json.loads(Path(scenario_path).read_text(encoding='utf-8'))
    adapter = adapters.ADAPTERS[engine](*sys.argv[4:5])
    base = adapter.base
    o, d = scenario['pair']['o'], scenario['pair']['d']
    vfile = Path(out_dir, 'version.txt')  # written by the workflow when it started the engine
    version = vfile.read_text(encoding='utf-8').strip() if vfile.exists() else ''
    result = {'engine': engine, 'version': version or adapter.version(), 'objective': OBJECTIVE[engine],
              'matching': MATCHING[engine], 'pair': scenario['pair']['id']}
    route, summary = route_summary(adapter, o, d)
    result['route'] = summary
    # 1. routing speed
    plan = timeit(lambda: adapter.route(o, d))
    geom = timeit(lambda: geometry_only(engine, base, o, d))
    trivial = timeit(lambda: http(base + TRIVIAL[engine]))
    result['speed'] = {'plan_with_instructions_ms': stats(plan), 'plan_geometry_only_ms': stats(geom),
                       'http_overhead_ms': stats(trivial),
                       'plan_minus_overhead_p50_ms': round(st.median(plan) - st.median(trivial), 2),
                       'geometry_minus_overhead_p50_ms': round(st.median(geom) - st.median(trivial), 2)}
    # 2-3. the drive
    conds, tracks = {}, {}
    for c in sim.CONDITIONS:
        drive = sim.make_drive(route['geometry'], c, scenario['seed'])
        fixes = [f for f in drive['fixes'] if f['delivered']]
        t = time.perf_counter()
        try:
            answers = MATCHERS[engine](base, fixes)
            err = ''
        except Exception as exc:  # noqa: BLE001  (an engine failing a condition is a result, not a crash)
            answers, err = {f['i']: None for f in fixes}, str(exc)[:300]
        ms = round((time.perf_counter() - t) * 1000, 1)
        m = metrics.score(route['geometry'], drive, answers)
        m.update(error=err, match_ms=ms, description=sim.DESCRIPTION[c])
        conds[c] = m
        tracks[c] = [{'i': f['i'], 'err': (round(metrics.score_one(drive, f, answers), 1) if answers.get(f['i']) else None)}
                     for f in fixes]
        print(f'{engine} {c}: answered {m["answered"]}/{m["fixes_delivered"]} p50 {m["err_p50_m"]} p95 '
              f'{m["err_p95_m"]} max {m["err_max_m"]} {err}', flush=True)
    result['conditions'] = conds
    result['tracks'] = tracks
    result['route_geometry'] = [[round(a, 6), round(b, 6)] for a, b in route['geometry']]  # artifact only, never committed
    result['length_m'] = round(sim.Path(route['geometry']).length, 1)
    Path(out_dir).mkdir(parents=True, exist_ok=True)
    Path(out_dir, f'drive0_{engine}.json').write_text(json.dumps(result), encoding='utf-8')


if __name__ == '__main__':
    main()
