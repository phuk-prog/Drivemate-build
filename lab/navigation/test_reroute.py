"""Synthetic tests for faults.py and run_reroute.py (no OSM data, no engines): python3 -m unittest test_reroute"""
import unittest

import faults
import run_reroute

LAT0, LON0, STEP = 53.39, -2.20, 0.0009  # grid of streets about 100 m (N-S) / 60 m (E-W) apart


def grid(n=15):
    g = faults.Graph()
    for i in range(n):  # east-west streets, then north-south streets
        g.add_way([(LON0 + j * STEP, LAT0 + i * STEP) for j in range(n)], {'highway': 'residential'})
        g.add_way([(LON0 + i * STEP, LAT0 + j * STEP) for j in range(n)], {'highway': 'residential'})
    return g


def street_route(n=15):
    return [[LAT0 + 7 * STEP, LON0 + j * STEP] for j in range(1, n - 1)]


class FaultTests(unittest.TestCase):
    def test_fault_is_on_a_side_road_off_the_route(self):
        import random
        g, route = grid(), street_route()
        f = faults.make_fault(g, route, random.Random(1))
        self.assertIsNotNone(f)
        pos = tuple(f['position'])
        self.assertIsNotNone(g.snap(pos[0], pos[1], 1))  # a real road vertex
        self.assertGreaterEqual(faults.distance_to_route(pos, route), faults.MIN_OFF_ROUTE_M)
        self.assertGreaterEqual(f['along_m'], faults.MIN_BEHIND_M)
        self.assertGreaterEqual(f['wrong_m'], 75)
        # heading is roughly north or south (the side streets), not along the route
        self.assertTrue(f['heading'] < 20 or f['heading'] > 340 or 160 < f['heading'] < 200, f['heading'])

    def test_deterministic(self):
        pairs = [{'id': f'p{i}', 'd': [LAT0, LON0]} for i in range(5)]
        a = faults.generate(grid(), pairs, lambda p: street_route(), target=5)
        b = faults.generate(grid(), pairs, lambda p: street_route(), target=5)
        self.assertEqual(a, b)
        self.assertEqual(len(a), 5)
        self.assertEqual(a[0]['id'], 'fault-000')
        self.assertEqual(set(a[0]), {'id', 'pair', 'position', 'heading', 'along_m', 'kind', 'junction', 'dest',
                                     'wrong_m', 'wrong_highway'})

    def test_oneway_street_cannot_be_entered_backwards(self):
        g = faults.Graph()
        g.add_way([(LON0, LAT0), (LON0 + STEP, LAT0), (LON0 + 2 * STEP, LAT0)], {'highway': 'residential'})
        g.add_way([(LON0 + STEP, LAT0 + STEP), (LON0 + STEP, LAT0)], {'highway': 'residential', 'oneway': 'yes'})
        j = faults.key(LAT0, LON0 + STEP)
        self.assertNotIn(faults.key(LAT0 + STEP, LON0 + STEP), g.out[j])
        self.assertIn(faults.key(LAT0 + STEP, LON0 + STEP), g.und[j])


class DetourTests(unittest.TestCase):
    def test_detour_pct(self):
        self.assertEqual(run_reroute.detour_pct(150, 100), 50.0)
        self.assertEqual(run_reroute.detour_pct(100, 100), 0.0)
        self.assertIsNone(run_reroute.detour_pct(None, 100))
        self.assertIsNone(run_reroute.detour_pct(100, 0))

    def test_run_rows(self):
        class Fake:
            def route(self, o, d, heading=None):
                if o == [1, 1]:
                    raise ValueError('NoRoute')
                return (1000.0, 60.0) if heading is None else (1500.0, 90.0)

        fs = [{'id': 'fault-000', 'pair': 'p', 'position': [2, 2], 'heading': 90, 'junction': [3, 3], 'dest': [4, 4]},
              {'id': 'fault-001', 'pair': 'q', 'position': [1, 1], 'heading': 0, 'junction': [3, 3], 'dest': [4, 4]}]
        rows = run_reroute.run(Fake(), fs)
        self.assertTrue(rows[0]['ok'])
        self.assertEqual(rows[0]['detour_pct'], 50.0)
        self.assertFalse(rows[1]['ok'])
        self.assertIsNone(rows[1]['detour_pct'])


if __name__ == '__main__':
    unittest.main()
