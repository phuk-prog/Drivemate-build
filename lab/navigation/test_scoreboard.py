import json
import tempfile
import unittest
from pathlib import Path

import scoreboard as sb


def line(lat_offset=0.0, n=30):
    """A straight north-going polyline (lat, lon), about 20 m per point."""
    return [[53.40 + lat_offset + i * 0.0002, -2.2] for i in range(n)]


def row(i, ok=True, dur=600, geom=None, s='pack', **kw):
    r = {'id': i, 'set': s, 'band': 'short', 'crow_m': 1000, 'ok': ok, 'error': '' if ok else 'x', 'ms': 5,
         'distance_m': 1000, 'duration_s': dur if ok else 0, 'geometry': (geom or line()) if ok else []}
    r.update(kw)
    return r


def write(d, name, engine, rows):
    (Path(d) / name).write_text(json.dumps({'engine': engine, 'rows': rows}), encoding='utf-8')


def instr(**kw):
    base = dict(steps=10, named_steps=10, text_steps=10, roundabouts=2, exit_numbers=2, lane_steps=10)
    base.update(kw)
    return base


class ScoreboardTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.d = self.tmp.name

    def tearDown(self):
        self.tmp.cleanup()

    def all_engines(self, dm_rows=None, dm_name='drivemate-app', n=10, **kw):
        ids = [f'p{i}' for i in range(n)]
        for e in sb.OTHERS:
            write(self.d, f'{e}.json', e, [row(i, **kw) for i in ids] + [row('other', s='gm')])
        if dm_rows is not False:
            write(self.d, 'dm.json', dm_name, dm_rows or [row(i, **kw) for i in ids])
        return ids

    def test_empty_dir_does_not_crash(self):
        r = sb.score(self.d)
        self.assertFalse(r['goal_met'])
        self.assertTrue(all(m['status'] == 'NO-DATA' for m in r['metrics'].values()))
        self.assertIn('Goal met: NO', sb.to_markdown(r))

    def test_judge_noise_band(self):
        self.assertEqual(sb.judge(0.90, 0.91, 0.02)[0], 'MATCH')
        self.assertEqual(sb.judge(0.80, 0.91, 0.02)[0], 'BEHIND')
        self.assertEqual(sb.judge(0.95, 0.91, 0.02)[0], 'BEAT')
        self.assertEqual(sb.judge(0.11, 0.10, 0.02, higher_better=False)[0], 'MATCH')
        self.assertEqual(sb.judge(0.20, 0.10, 0.02, higher_better=False)[0], 'BEHIND')
        self.assertEqual(sb.judge(None, 0.1, 0.02)[0], 'NO-DATA')

    def test_reliability_and_only_pack_counts(self):
        ids = self.all_engines(dm_rows=False)
        write(self.d, 'dm.json', 'drivemate-app', [row(i, ok=(k < 5)) for k, i in enumerate(ids)])
        m = sb.score(self.d)['metrics']['reliability']
        self.assertEqual(m['drivemate'], 0.5)
        self.assertEqual(m['best_other'], 1.0)
        self.assertEqual(m['status'], 'BEHIND')

    def test_reliability_beat_and_match(self):
        ids = self.all_engines(dm_rows=False)
        write(self.d, 'osrm.json', 'osrm', [row(i, ok=(k < 8)) for k, i in enumerate(ids)])
        write(self.d, 'valhalla.json', 'valhalla', [row(i, ok=(k < 8)) for k, i in enumerate(ids)])
        write(self.d, 'graphhopper.json', 'graphhopper', [row(i, ok=(k < 8)) for k, i in enumerate(ids)])
        write(self.d, 'dm.json', 'drivemate-app', [row(i) for i in ids])
        self.assertEqual(sb.score(self.d)['metrics']['reliability']['status'], 'BEAT')

    def test_prefers_app_engine_and_falls_back(self):
        ids = self.all_engines(dm_rows=False)
        write(self.d, 'a.json', 'drivemate', [row(i) for i in ids])
        self.assertEqual(sb.score(self.d)['drivemate_engine'], 'drivemate')
        write(self.d, 'b.json', 'drivemate-app', [row(i) for i in ids])
        self.assertEqual(sb.score(self.d)['drivemate_engine'], 'drivemate-app')

    def test_agreement_detects_off_road_route(self):
        ids = self.all_engines(dm_rows=False)
        write(self.d, 'dm.json', 'drivemate-app', [row(i, geom=line(0.5)) for i in ids])
        m = sb.score(self.d)['metrics']['agreement']
        self.assertEqual(m['status'], 'BEHIND')
        self.assertGreater(m['best_other'], 0.5)
        self.assertLess(m['drivemate'], 0.1)

    def test_agreement_all_same_matches(self):
        self.all_engines()
        m = sb.score(self.d)['metrics']['agreement']
        self.assertIn(m['status'], ('MATCH', 'BEAT'))
        self.assertAlmostEqual(m['drivemate'], 1.0, places=2)

    def test_eta_no_data_without_reference(self):
        self.all_engines()
        self.assertEqual(sb.score(self.d)['metrics']['eta_accuracy']['status'], 'NO-DATA')

    def test_eta_with_reference(self):
        ids = self.all_engines(dm_rows=False)
        write(self.d, 'dm.json', 'drivemate-app', [row(i, dur=900) for i in ids])
        ref = {e: {i: 600 for i in ids} for e in ('osrm', 'valhalla', 'graphhopper', 'drivemate-app')}
        (Path(self.d) / 'eta_reference.json').write_text(json.dumps({'model': 'toy', 'rows': ref}))
        m = sb.score(self.d)['metrics']['eta_accuracy']
        self.assertEqual(m['status'], 'BEHIND')
        self.assertAlmostEqual(m['drivemate'], 0.5)
        self.assertEqual(m['best_other'], 0.0)
        self.assertIn('proxy model', m['note'])

    def reroute_file(self, engine, ok_n, detour, total=10, ids=None):
        rows = [{'id': f'f{k}', 'pair': f'p{k}', 'ok': k < ok_n, 'ms': 5, 'detour_pct': detour,
                 'new_duration_s': 700} for k in range(total)]
        (Path(self.d) / f'reroute_{engine}.json').write_text(json.dumps({'engine': engine, 'rows': rows}))

    def test_reroute(self):
        self.all_engines()
        self.assertEqual(sb.score(self.d)['metrics']['reroute']['status'], 'NO-DATA')
        for e in sb.OTHERS:
            self.reroute_file(e, 10, 10.0)
        self.reroute_file('drivemate-app', 10, 10.5)
        self.assertEqual(sb.score(self.d)['metrics']['reroute']['status'], 'MATCH')
        self.reroute_file('drivemate-app', 10, 30.0)
        m = sb.score(self.d)['metrics']['reroute']
        self.assertEqual(m['status'], 'BEHIND')
        self.assertEqual(m['detour_status'], 'BEHIND')
        self.reroute_file('drivemate-app', 5, 10.0)
        self.assertEqual(sb.score(self.d)['metrics']['reroute']['status'], 'BEHIND')

    def test_guidance(self):
        ids = self.all_engines(dm_rows=False, **instr())
        write(self.d, 'dm.json', 'drivemate-app', [row(i, **instr(named_steps=5, lane_steps=0)) for i in ids])
        m = sb.score(self.d)['metrics']['guidance']
        self.assertEqual(m['best_other'], 1.0)
        self.assertAlmostEqual(m['drivemate'], (0.5 + 1.0 + 0.0 + 1.0) / 4)
        self.assertEqual(m['status'], 'BEHIND')

    def test_guidance_raw_engine_has_no_data(self):
        self.all_engines(dm_name='drivemate')
        self.assertEqual(sb.score(self.d)['metrics']['guidance']['status'], 'NO-DATA')

    def test_goal_met_and_outputs(self):
        ids = self.all_engines(**instr())
        ref = {e: {i: 600 for i in ids} for e in ('osrm', 'valhalla', 'graphhopper', 'drivemate-app')}
        (Path(self.d) / 'eta_reference.json').write_text(json.dumps({'model': 'toy', 'rows': ref}))
        for e in sb.OTHERS + ('drivemate-app',):
            self.reroute_file(e, 10, 10.0)
        out = Path(self.d) / 'out'
        out.mkdir()
        sb.main([self.d, '--out-json', str(out / 's.json'), '--out-md', str(out / 's.md')])
        res = json.loads((out / 's.json').read_text())
        self.assertTrue(res['goal_met'])
        self.assertIn('OpenStreetMap', (out / 's.md').read_text())

    def test_no_geometry_leaks_into_output(self):
        self.all_engines()
        self.assertNotIn('"geometry"', json.dumps(sb.score(self.d)))


if __name__ == '__main__':
    unittest.main()
