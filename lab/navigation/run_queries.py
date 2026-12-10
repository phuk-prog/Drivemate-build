#!/usr/bin/env python3
"""run_queries.py ENGINE PAIRS.json OUT.json [BASE_URL]: ask one engine for every pair and save the results."""
import json
import sys

from adapters import ADAPTERS, timed


def main():
    engine, pairs_path, out = sys.argv[1:4]
    adapter = ADAPTERS[engine](*sys.argv[4:5])
    pairs = json.load(open(pairs_path))
    timed(adapter, pairs[0]['o'], pairs[0]['d'])  # warm-up, not recorded
    rows = []
    for p in pairs:
        r = timed(adapter, p['o'], p['d'])
        r.update(id=p['id'], set=p['set'], band=p['band'], crow_m=p['crow_m'])
        rows.append(r)
    ok = sum(1 for r in rows if r['ok'])
    json.dump({'engine': engine, 'version': adapter.version(), 'pairs': len(rows), 'ok': ok, 'rows': rows},
              open(out, 'w'))
    print(f'{engine}: {ok}/{len(rows)} routes')


if __name__ == '__main__':
    main()
