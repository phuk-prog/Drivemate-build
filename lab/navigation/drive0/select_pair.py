#!/usr/bin/env python3
"""select_pair.py PAIRS.json RESULTS_DIR OUT.json: choose the drive0 pair, deterministically.

Rule: set `pack`; every engine (osrm, valhalla, graphhopper, drivemate) routed it; straight-line distance 600-1200 m;
every engine's route 900-1800 m; every engine's route has at least 4 turns by analyze.geo_turns (the engine-neutral
geometric count); the smallest id wins. RESULTS_DIR holds <engine>/<engine>.json as downloaded from the lab artifacts."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from analyze import geo_turns  # noqa: E402

ENGINES = ('osrm', 'valhalla', 'graphhopper', 'drivemate')


def eligible(pair, rows):
    if pair['set'] != 'pack' or not 600 <= pair['crow_m'] <= 1200:
        return False
    rs = [r.get(pair['id']) for r in rows]
    if not all(r and r['ok'] for r in rs):
        return False
    if not all(900 <= r['distance_m'] <= 1800 for r in rs):
        return False
    return all(sum(geo_turns(r['geometry']).values()) >= 4 for r in rs)


def choose(pairs, rows):
    ok = sorted(p['id'] for p in pairs if eligible(p, rows))
    return ok[0] if ok else None, ok


def main():
    pairs = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
    base = Path(sys.argv[2])
    rows = [{r['id']: r for r in json.loads((base / e / f'{e}.json').read_text(encoding='utf-8'))['rows']} for e in ENGINES]
    best, ok = choose(pairs, rows)
    if best is None:
        raise SystemExit('no eligible pair')
    p = next(q for q in pairs if q['id'] == best)
    scenario = {'id': 'drive0', 'pair': {k: p[k] for k in ('id', 'set', 'band', 'o', 'd', 'crow_m')},
                'selection': {'rule': 'pack pair; all four engines routed it; crow 600-1200 m; every route 900-1800 m; '
                                      'every route >= 4 geometric turns; smallest id',
                              'eligible_ids': ok},
                'speed_mps': 13.4, 'seed': 20261211, 'fix_interval_s': 1}
    Path(sys.argv[3]).write_text(json.dumps(scenario, indent=1) + '\n', encoding='utf-8')
    print('chosen', best, 'of', len(ok), 'eligible')


if __name__ == '__main__':
    main()
