"""Unit tests for ladder.py scoring (synthetic routes, no engines needed).  python3 -m unittest test_ladder"""
import json
import tempfile
import unittest
from pathlib import Path

import ladder

O, D = [53.4080, -2.1600], [53.4080, -2.1540]   # about 400 m east-west
MID = [53.4080, -2.1570]


def straight(n=20):
    return [[O[0], O[1] + (D[1] - O[1]) * k / n] for k in range(n + 1)]


def detour():
    up = 53.4110  # about 330 m north
    return [O, [up, O[1]], [up, D[1]], D]


def row(pid, geom, dist, dur, ok=True, ms=5.0):
    if not ok:
        return {'id': pid, 'ok': False, 'error': 'NoRoute', 'ms': ms}
    return {'id': pid, 'ok': True, 'geometry': geom, 'distance_m': dist, 'duration_s': dur, 'ms': ms}


def write(dirpath, engine, rows):
    Path(dirpath, f'{engine}.json').write_text(json.dumps({'engine': engine, 'version': 't', 'rows': rows}))


class LadderTest(unittest.TestCase):
    def run_case(self, dm_row, refs=None):
        with tempfile.TemporaryDirectory() as d:
            pair = {'id': 'rung1-00', 'set': 'pack', 'band': 'rung1', 'o': O, 'd': D, 'crow_m': 400}
            Path(d, 'pairs.json').write_text(json.dumps([pair]))
            refs = refs or {e: row('rung1-00', straight(), 400, 60) for e in ladder.REFERENCES}
            for e, r in refs.items():
                write(d, e, [r])
            write(d, 'drivemate', [dm_row])
            return ladder.score(d, 1)

    def test_identical_route_passes_and_moves_up(self):
        res = self.run_case(row('rung1-00', straight(7), 402, 62))
        self.assertTrue(res['passed'], res['results']['drivemate'])
        self.assertEqual(res['next_rung'], 2)
        self.assertEqual(res['summary']['osrm']['score_pct'], 100.0)

    def test_detour_is_located(self):
        res = self.run_case(row('rung1-00', detour(), 1060, 150))
        fails = ' '.join(res['results']['drivemate'][0]['fails'])
        self.assertIn('different roads', fails)
        self.assertIn('length 1060 m', fails)
        self.assertNotIn('travel time', fails)  # different roads: judged by average speed, which is normal here
        self.assertIn('from [53.408', fails)  # where it leaves the expected route
        self.assertFalse(res['passed'])
        self.assertEqual(res['next_rung'], 1)

    def test_same_roads_but_optimistic_time(self):
        # travel time is reported but not scored (no validated reference yet)
        res = self.run_case(row('rung1-00', straight(7), 400, 20))
        r = res['results']['drivemate'][0]
        self.assertEqual(r['fails'], [])
        self.assertIn('travel time 20 s vs 60 s', ' '.join(r['info']))
        ladder.TIME_COUNTS = True
        try:
            res = self.run_case(row('rung1-00', straight(7), 400, 20))
            self.assertIn('travel time 20 s vs 60 s', ' '.join(res['results']['drivemate'][0]['fails']))
        finally:
            ladder.TIME_COUNTS = False

    def run_with_diag(self, dm_row, refs, diag):
        with tempfile.TemporaryDirectory() as d:
            pair = {'id': 'rung1-00', 'set': 'pack', 'band': 'rung1', 'o': O, 'd': D, 'crow_m': 400}
            Path(d, 'pairs.json').write_text(json.dumps([pair]))
            for e, r in refs.items():
                write(d, e, [r])
            write(d, 'drivemate', [dm_row])
            Path(d, 'diagnose.json').write_text(json.dumps(diag))
            return ladder.score(d, 1)

    def test_rule_breaking_reference_is_not_expected(self):
        refs = {'osrm': row('rung1-00', detour(), 1060, 150),
                'valhalla': row('rung1-00', straight(), 400, 60),
                'graphhopper': row('rung1-00', straight(), 400, 60)}
        bad = [{'kind': 'banned-turn', 'at': MID, 'rule': 'no_left_turn'}]
        diag = {'rules': {'valhalla': {'rung1-00': bad}, 'graphhopper': {'rung1-00': bad}}, 'quality': {}}
        res = self.run_case_dm_detour = self.run_with_diag(row('rung1-00', detour(), 1060, 150), refs, diag)
        r = res['results']['drivemate'][0]
        self.assertEqual(r['values']['expected'], 'osrm')
        self.assertEqual(r['fails'], [])
        self.assertIn('road rule', ' '.join(res['results']['valhalla'][0]['fails']))

    def test_route_of_another_engine_is_an_accepted_alternative(self):
        north = [O, [53.4084, -2.1590], [53.4084, -2.1550], D]   # about 6 % longer than straight
        refs = {'osrm': row('rung1-00', straight(), 400, 60), 'graphhopper': row('rung1-00', straight(), 400, 60),
                'valhalla': row('rung1-00', north, 425, 62)}
        res = self.run_case(row('rung1-00', north, 425, 61), refs)
        r = res['results']['drivemate'][0]
        self.assertEqual(r['fails'], [])
        self.assertEqual(r['values']['alternative_of'], 'valhalla')
        # ...but not when it is much longer than the agreed route
        refs['valhalla'] = row('rung1-00', detour(), 1060, 150)
        res = self.run_case(row('rung1-00', detour(), 1060, 150), refs)
        self.assertIn('different roads', ' '.join(res['results']['drivemate'][0]['fails']))

    def test_different_roads_are_fine_when_as_good_by_the_neutral_model(self):
        north = [O, [53.4084, -2.1590], [53.4084, -2.1550], D]
        refs = {e: row('rung1-00', straight(), 400, 60) for e in ladder.REFERENCES}
        q = {e: {'rung1-00': {'uturns': 0, 'service_m': 0, 'ref_s': 70.0}} for e in ladder.REFERENCES}
        q['drivemate'] = {'rung1-00': {'uturns': 0, 'service_m': 0, 'ref_s': 68.0}}
        res = self.run_with_diag(row('rung1-00', north, 425, 61), refs, {'rules': {}, 'quality': q})
        r = res['results']['drivemate'][0]
        self.assertEqual(r['fails'], [])
        self.assertTrue(r['values']['equal_quality'])
        # slower by the neutral model: still a fault
        q['drivemate']['rung1-00']['ref_s'] = 80.0
        res = self.run_with_diag(row('rung1-00', north, 425, 61), refs, {'rules': {}, 'quality': q})
        self.assertIn('different roads', ' '.join(res['results']['drivemate'][0]['fails']))
        # an illegal route is never rescued by it
        q['drivemate']['rung1-00']['ref_s'] = 60.0
        res = self.run_with_diag(row('rung1-00', north, 425, 61), refs,
                                 {'rules': {'drivemate': {'rung1-00': [{'kind': 'wrong way', 'at': [53.4, -2.1]}]}}, 'quality': q})
        self.assertIn('road rule', ' '.join(res['results']['drivemate'][0]['fails']))

    def test_pairs_skip_points_cars_cannot_reach(self):
        main = [({'highway': 'residential'}, [(1.0, 1.0), (1.0, 1.1), (1.0, 1.2)]),
                ({'highway': 'residential'}, [(1.0, 1.2), (1.0, 1.3)])]
        pocket = [({'highway': 'residential'}, [(2.0, 2.0), (2.0, 2.1)]),
                  ({'highway': 'unclassified', 'motor_vehicle': 'no'}, [(2.0, 2.1), (1.0, 1.3)])]   # only link: no cars
        net = ladder.largest_car_network(main + pocket)
        self.assertIn((1.0, 1.1), net)
        self.assertNotIn((2.0, 2.0), net)
        self.assertFalse(ladder.car_can_use({'highway': 'service', 'access': 'customers'}))
        self.assertTrue(ladder.car_can_use({'highway': 'service', 'access': 'customers', 'motor_vehicle': 'yes'}))
        self.assertFalse(ladder.car_can_use({'highway': 'residential', 'motor_vehicle:conditional': 'no @ (10:00-16:00)'}))
        pts = [(53.40 + i * 0.002, -2.15) for i in range(12)]
        bad = {pts[3], pts[7]}
        pairs = ladder.make_pairs(pts, 1, bad)
        for p in pairs:
            self.assertNotIn(tuple(p['o']), bad)
            self.assertNotIn(tuple(p['d']), bad)
        # points that were reachable keep their draws: same sequence with and without an empty bad set
        same = ladder.make_pairs(pts, 1)
        self.assertEqual(len(pairs), len(same))

    def test_service_shortcut_and_uturn_from_driven_roads(self):
        refs = {e: row('rung1-00', straight(), 400, 60) for e in ladder.REFERENCES}
        q = {e: {'rung1-00': {'uturns': 0, 'service_m': 0}} for e in ladder.REFERENCES}
        q['drivemate'] = {'rung1-00': {'uturns': 1, 'service_m': 80}}
        res = self.run_with_diag(row('rung1-00', straight(7), 400, 60), refs, {'rules': {}, 'quality': q})
        fails = ' '.join(res['results']['drivemate'][0]['fails'])
        self.assertIn('1 U-turn', fails)
        self.assertIn('80 m of service road', fails)

    def test_no_route(self):
        res = self.run_case(row('rung1-00', None, 0, 0, ok=False))
        self.assertIn('no route', res['results']['drivemate'][0]['fails'][0])
        self.assertEqual(res['summary']['drivemate']['checks_pct']['found'], 0.0)

    def test_far_start_and_slow(self):
        g = [[O[0] + 0.0005, O[1]]] + straight()[1:]
        res = self.run_case(row('rung1-00', g, 405, 60, ms=1500))
        fails = ' '.join(res['results']['drivemate'][0]['fails'])
        self.assertIn('starts 55', fails)
        self.assertIn('took 1500 ms', fails)

    def test_disagreeing_references_accept_any_match(self):
        refs = {'osrm': row('rung1-00', straight(), 400, 60),
                'valhalla': row('rung1-00', detour(), 1060, 120),
                'graphhopper': row('rung1-00', [O, [53.4050, O[1]], [53.4050, D[1]], D], 1070, 125)}
        res = self.run_case(row('rung1-00', straight(5), 400, 70), refs)
        r = res['results']['drivemate'][0]
        self.assertIn('disagree', r['ambiguous'])
        self.assertNotIn('matches no other', ' '.join(r['fails']))

    def test_uturn_detected(self):
        back = [O, MID, [MID[0], MID[1] - 0.0010], MID, D]  # 66 m spur back west then return
        self.assertGreaterEqual(ladder.uturns(back), 1)
        self.assertEqual(ladder.uturns(straight()), 0)

    def test_rungs_inside_pack(self):
        for spec in ladder.RUNGS.values():
            s, w, n, e = spec['box']
            self.assertTrue(53.365 <= s < n <= 53.425 and -2.245 <= w < e <= -2.135)



class LatencyTest(unittest.TestCase):
    def test_nearest_rank_percentiles_keep_slow_results(self):
        L = ladder.latency(list(range(1, 101)) + [None])
        self.assertEqual((L['n'], L['p50'], L['p95'], L['p99'], L['max']), (100, 50, 95, 99, 100))
        self.assertTrue(L['local_p95_met'])
        self.assertFalse(ladder.latency([10] * 94 + [600] * 6)['local_p95_met'])
        self.assertIsNone(ladder.latency([None]))

    def test_baseline_pairs_alternate_development_and_validation(self):
        pts = [(53.40 + i * 0.001, -2.20 + (i % 7) * 0.003) for i in range(60)]
        spec = dict(ladder.RUNGS[5])
        try:
            ladder.RUNGS[5] = dict(spec, pairs=20)
            out = ladder.make_pairs(pts, 5)
        finally:
            ladder.RUNGS[5] = spec
        self.assertEqual([p['split'] for p in out[:4]], ['development', 'validation', 'development', 'validation'])
        self.assertEqual(len({p['id'] for p in out}), 20)

if __name__ == '__main__':
    unittest.main()
