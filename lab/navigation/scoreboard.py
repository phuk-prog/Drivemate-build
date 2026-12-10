#!/usr/bin/env python3
"""scoreboard.py RESULTS_DIR [--out-json scoreboard.json] [--out-md scoreboard.md]

Scores DriveMate against the best of the other engines (osrm, valhalla, graphhopper) on the `pack` pairs,
on five metrics. Only derived numbers are written; route shapes are read for the overlap metric and never
copied out. Missing engines or files give NO-DATA, never a crash. See SCOREBOARD.md and LEGAL.md."""
import argparse
import itertools
import json
import statistics as st
import sys
from pathlib import Path

from analyze import similarity

OTHERS = ('osrm', 'valhalla', 'graphhopper')
DM_PREFERENCE = ('drivemate-app', 'drivemate')
SKIP_FILES = ('pairs.json', 'eta_reference.json')
# Noise bands. Rates are fractions (0.01 = one percentage point).
TOL = {'reliability': 0.01, 'agreement': 0.02, 'eta_error': 0.02, 'guidance': 0.02,
       'reroute_success': 0.01, 'reroute_detour_rel': 0.10, 'reroute_detour_floor': 0.5}
PROXY_NOTE = ('The travel-time reference is a proxy model, not ground truth: it measures agreement with that '
              'model, not with real drives.')


def read_json(path):
    try:
        return json.loads(Path(path).read_text(encoding='utf-8'))
    except (OSError, ValueError):
        return None


def load_results(directory):
    """{engine: {pair id: row}} from every *.json with a top-level list of 'rows' (searched recursively)."""
    out = {}
    for f in sorted(Path(directory).rglob('*.json')):
        if f.name in SKIP_FILES or f.name.startswith('reroute_'):
            continue
        d = read_json(f)
        if isinstance(d, dict) and isinstance(d.get('rows'), list) and d.get('engine'):
            rows = {r['id']: r for r in d['rows'] if isinstance(r, dict) and 'id' in r}
            out.setdefault(d['engine'], {}).update(rows)
    return out


def load_reroutes(directory):
    out = {}
    for f in sorted(Path(directory).rglob('reroute_*.json')):
        d = read_json(f)
        if isinstance(d, dict) and isinstance(d.get('rows'), list):
            engine = d.get('engine') or f.stem[len('reroute_'):]
            out.setdefault(engine, []).extend(r for r in d['rows'] if isinstance(r, dict))
    return out


def pack_ids(data, directory):
    """Pair ids of set `pack`: from row `set` fields, else from pairs.json if present."""
    ids = {i for rows in data.values() for i, r in rows.items() if r.get('set') == 'pack'}
    pairs = read_json(Path(directory) / 'pairs.json')
    if isinstance(pairs, list):
        ids |= {p['id'] for p in pairs if isinstance(p, dict) and p.get('set') == 'pack'}
    return ids


def median(values):
    values = list(values)
    return st.median(values) if values else None


def judge(dm, best, tol, higher_better=True):
    """(status, gap). gap > 0 means DriveMate is ahead of the best other engine; differences inside the
    noise band are MATCH, never BEHIND."""
    if dm is None or best is None:
        return 'NO-DATA', None
    gap = dm - best if higher_better else best - dm
    if gap > 0:
        return 'BEAT', gap
    return ('MATCH' if gap >= -tol else 'BEHIND'), gap


def best_of(values, higher_better=True):
    """(engine, value) of the best entry in {engine: value}, ignoring None."""
    have = {e: v for e, v in values.items() if v is not None}
    if not have:
        return None, None
    pick = max if higher_better else min
    e = pick(have, key=have.get)
    return e, have[e]


def split(values, dm):
    """Split {engine: value} into (dm value, others only) and recompute best over the others."""
    others = {e: v for e, v in values.items() if e != dm}
    return values.get(dm), others


def build(label, unit, values, dm, tol, higher_better=True, note='', extra=None):
    dm_val, others = split(values, dm)
    best_engine, best = best_of(others, higher_better)
    status, gap = judge(dm_val, best, tol, higher_better)
    return {'label': label, 'unit': unit, 'higher_is_better': higher_better, 'tolerance': tol,
            'drivemate': dm_val, 'others': others, 'best_other': best, 'best_other_engine': best_engine,
            'status': status, 'gap': gap, 'note': note, **(extra or {})}


# ---- the five metrics -------------------------------------------------------------------------------------

def reliability(data, ids, engines, dm):
    values = {}
    for e in engines:
        rows = [data[e][i] for i in ids if i in data[e]]
        values[e] = sum(1 for r in rows if r.get('ok')) / len(ids) if rows and ids else None
    return build('Reliability (share of pack pairs routed)', 'share', values, dm, TOL['reliability'])


def road_agreement(data, ids, engines, dm):
    usable = [e for e in engines if any(data[e].get(i, {}).get('geometry') for i in ids)]
    values = {e: None for e in engines}
    common = [i for i in sorted(ids) if all(data[e].get(i, {}).get('ok') and data[e][i].get('geometry')
                                            for e in usable)]
    if len(usable) >= 2 and common:
        sims = {}
        for a, b in itertools.combinations(usable, 2):
            for i in common:
                sims[(a, b, i)] = sims[(b, a, i)] = similarity(data[a][i]['geometry'], data[b][i]['geometry'])
        for e in usable:
            others = [o for o in usable if o != e]
            values[e] = median(st.mean(sims[(e, o, i)] for o in others) for i in common)
    note = f'median over {len(common)} pairs every engine routed; engines compared: {", ".join(usable)}'
    return build('Road agreement (median overlap with the other engines)', 'share', values, dm,
                 TOL['agreement'], note=note)


def eta_error(data, ids, engines, dm, reference):
    ref_rows = reference.get('rows', {}) if isinstance(reference, dict) else {}
    errs = {}
    for e in engines:
        ref = ref_rows.get(e) or {}
        per = {}
        for i in ids:
            r, t = data[e].get(i), ref.get(i)
            if r and r.get('ok') and r.get('duration_s') is not None and t and t > 0:
                per[i] = abs(r['duration_s'] - t) / t
        if per:
            errs[e] = per
    values = {e: None for e in engines}
    common = sorted(set.intersection(*[set(p) for p in errs.values()])) if errs else []
    if dm in errs and common:
        for e in errs:
            values[e] = median(errs[e][i] for i in common)
    model = reference.get('model', '?') if isinstance(reference, dict) else '?'
    note = f'{PROXY_NOTE} Reference model: {model}. Median absolute percentage error over {len(common)} pairs.'
    return build('Travel-time accuracy (median abs. error vs reference)', 'share', values, dm, TOL['eta_error'],
                 higher_better=False, note=note)


def reroute(reroutes, ids, engines, dm):
    succ, detour = {}, {}
    for e in engines:
        rows = [r for r in reroutes.get(e, []) if not ids or r.get('pair') in ids]
        succ[e] = sum(1 for r in rows if r.get('ok')) / len(rows) if rows else None
        detour[e] = median(r['detour_pct'] for r in rows if r.get('ok') and r.get('detour_pct') is not None)
    m = build('Wrong-turn recovery (success share; median detour %)', 'share', succ, dm,
              TOL['reroute_success'], extra={'detour_pct': detour})
    dm_d = detour.get(dm)
    d_engine, d_best = best_of({e: v for e, v in detour.items() if e != dm}, higher_better=False)
    m['best_other_detour_pct'] = d_best
    if m['status'] != 'NO-DATA' and (dm_d is None or d_best is None):
        m['status'], m['gap'] = 'NO-DATA', None
    elif m['status'] != 'NO-DATA':
        d_status, d_gap = judge(dm_d, d_best, max(d_best * TOL['reroute_detour_rel'],
                                                  TOL['reroute_detour_floor']), higher_better=False)
        m['detour_status'], m['detour_gap_pct'] = d_status, d_gap
        s = m['status']
        m['status'] = ('BEHIND' if 'BEHIND' in (s, d_status) else
                       'BEAT' if (s, d_status) == ('BEAT', 'BEAT') else 'MATCH')
    m['note'] = 'detour_pct is lower-is-better; MATCH needs success within 1 point and detour within 10% relative.'
    return m


def guidance_score(rows):
    """Mean of: named-street share, roundabout exit-number share, instruction-text share, lane coverage.
    None when the engine reports no instruction fields."""
    rows = [r for r in rows if r.get('ok') and r.get('steps')]
    steps = sum(r['steps'] for r in rows)
    if not steps:
        return None
    total = lambda k: sum(r.get(k) or 0 for r in rows)
    parts = [total('named_steps') / steps, total('text_steps') / steps, min(1.0, total('lane_steps') / max(1, steps))]
    if total('roundabouts'):
        parts.append(min(1.0, total('exit_numbers') / total('roundabouts')))
    return sum(parts) / len(parts)


def guidance(data, ids, engines, dm):
    values = {e: guidance_score([data[e][i] for i in ids if i in data[e]]) for e in engines}
    return build('Guidance detail (composite of street names, exit numbers, text, lanes)', 'share', values, dm,
                 TOL['guidance'])


# ---- assembly and output ----------------------------------------------------------------------------------

def pick_drivemate(data, ids):
    for name in DM_PREFERENCE:
        if name in data and any(i in data[name] for i in ids):
            return name
    return None


def score(directory):
    data = load_results(directory)
    ids = pack_ids(data, directory)
    dm = pick_drivemate(data, ids)
    engines = ([dm] if dm else []) + [e for e in OTHERS if e in data]
    data = {e: data[e] for e in engines}
    dm_key = dm or 'drivemate'
    reference = read_json(next(iter(Path(directory).rglob('eta_reference.json')), Path('missing')))
    metrics = {
        'reliability': reliability(data, ids, engines, dm_key),
        'agreement': road_agreement(data, ids, engines, dm_key),
        'eta_accuracy': eta_error(data, ids, engines, dm_key, reference),
        'reroute': reroute(load_reroutes(directory), ids, engines, dm_key),
        'guidance': guidance(data, ids, engines, dm_key),
    }
    return {'drivemate_engine': dm, 'engines': engines, 'pack_pairs': len(ids), 'metrics': metrics,
            'goal_met': all(m['status'] in ('BEAT', 'MATCH') for m in metrics.values()),
            'eta_reference_note': PROXY_NOTE}


def fmt(v, unit='share'):
    return '-' if v is None else f'{v * 100:.1f}%'


def to_markdown(result):
    ms = result['metrics']
    lines = ['# DriveMate scoreboard', '',
             'Map data: (c) OpenStreetMap contributors. Derived metrics only; see LEGAL.md. '
             f'Pack pairs: {result["pack_pairs"]}. DriveMate engine: {result["drivemate_engine"] or "none found"}.',
             '', f'**Goal met: {"YES" if result["goal_met"] else "NO"}**', '', result['eta_reference_note'], '',
             '| Metric | DriveMate | Others | Best other | Status | Gap (pts, + = ahead) |', '|---|---:|---|---:|---|---:|']
    for m in ms.values():
        others = ', '.join(f'{e} {fmt(v)}' for e, v in m['others'].items()) or '-'
        gap = '-' if m['gap'] is None else f'{m["gap"] * 100:+.1f}'
        lines.append(f'| {m["label"]} | {fmt(m["drivemate"])} | {others} | {fmt(m["best_other"])}'
                     f'{" (" + m["best_other_engine"] + ")" if m["best_other_engine"] else ""} | {m["status"]} | {gap} |')
    rr = ms['reroute']
    if any(v is not None for v in rr['detour_pct'].values()):
        lines += ['', 'Median detour % after a wrong turn (lower is better): ' +
                  ', '.join(f'{e} {v:.1f}' for e, v in rr['detour_pct'].items() if v is not None)]
    behind = [m for m in ms.values() if m['status'] == 'BEHIND']
    lines += ['', '## Behind', '']
    if not behind:
        lines.append('Nothing is BEHIND.')
    for m in behind:
        lines.append(f'- {m["label"]}: DriveMate {fmt(m["drivemate"])} vs best other {fmt(m["best_other"])} '
                     f'({m["best_other_engine"]}); gap {m["gap"] * 100:+.1f} points, tolerance {m["tolerance"] * 100:.0f} '
                     f'points. {m["note"]}')
        if 'detour_status' in m:
            lines.append(f'  - detour: DriveMate {rr["detour_pct"].get(result["drivemate_engine"])} '
                         f'vs best other {m["best_other_detour_pct"]} ({m["detour_status"]})')
    nodata = [m['label'] for m in ms.values() if m['status'] == 'NO-DATA']
    if nodata:
        lines += ['', 'No data yet: ' + '; '.join(nodata) + '.']
    return '\n'.join(lines) + '\n'


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('results_dir')
    ap.add_argument('--out-json')
    ap.add_argument('--out-md')
    args = ap.parse_args(argv)
    result = score(args.results_dir)
    text = to_markdown(result)
    if args.out_json:
        Path(args.out_json).write_text(json.dumps(result, indent=2), encoding='utf-8')
    if args.out_md:
        Path(args.out_md).write_text(text, encoding='utf-8')
    print(text)
    return 0


if __name__ == '__main__':
    sys.exit(main())
