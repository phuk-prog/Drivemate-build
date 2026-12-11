import math
import unittest

import sim  # noqa: F401  (puts lab/navigation on sys.path)
import analyze
import metrics
from adapters import decode_polyline

# L-shaped then zigzag route with several turns, about 1.5 km (lat, lon)
def _route():
    pts, lat, lon = [(53.400, -2.200)], 53.400, -2.200
    for k, (dx, dy) in enumerate([(300, 0), (0, 250), (300, 0), (0, -250), (300, 0), (0, 250)]):
        n = max(1, int(math.hypot(dx, dy) // 25))
        for _ in range(n):
            lon += dx / n / sim.KX
            lat += dy / n / sim.KY
            pts.append((lat, lon))
    return pts


class SimTest(unittest.TestCase):
    def test_drive_basics(self):
        d = sim.make_drive(_route(), 'C0')
        p = sim.Path(_route())
        self.assertEqual(len(d['fixes']), int(p.length // sim.SPEED) + 1)
        f = d['fixes'][5]
        self.assertAlmostEqual(f['truth_along'], 5 * sim.SPEED, 1)
        self.assertEqual((f['lat'], f['lon']), (f['truth_lat'], f['truth_lon']))
        self.assertTrue(all(x['delivered'] for x in d['fixes']))

    def test_same_seed_same_noise_and_other_condition_differs(self):
        a = sim.make_drive(_route(), 'C1')['fixes']
        b = sim.make_drive(_route(), 'C1')['fixes']
        self.assertEqual(a, b)
        self.assertNotEqual(a[3]['lat'], sim.make_drive(_route(), 'C2')['fixes'][3]['lat'])

    def test_noise_level(self):
        d = sim.make_drive(_route(), 'C1')['fixes']
        err = [math.hypot((f['lon'] - f['truth_lon']) * sim.KX, (f['lat'] - f['truth_lat']) * sim.KY) for f in d]
        rms = math.sqrt(sum(e * e for e in err) / len(err) / 2)  # per-axis sigma
        self.assertTrue(3.5 < rms < 6.5, rms)

    def test_outliers_every_20(self):
        d = sim.make_drive(_route(), 'C2')['fixes']
        err = [math.hypot((f['lon'] - f['truth_lon']) * sim.KX, (f['lat'] - f['truth_lat']) * sim.KY) for f in d]
        out = [i for i, f in enumerate(d) if abs(err[i] - 40) < 0.02]
        self.assertGreaterEqual(len(out), len(d) // 20)
        for blk in range(len(d) // 20):
            self.assertEqual(sum(1 for i in out if blk * 20 <= i < blk * 20 + 20), 1)

    def test_dropout_c3(self):
        d = sim.make_drive(_route(), 'C3')
        miss = [f['i'] for f in d['fixes'] if not f['delivered']]
        self.assertEqual(len(miss), 10)
        self.assertAlmostEqual(miss[0] * sim.SPEED / d['length_m'], 0.4, delta=0.03)

    def test_dropout_c4_starts_100m_before_second_turn(self):
        r = _route()
        d = sim.make_drive(r, 'C4')
        miss = [f['i'] for f in d['fixes'] if not f['delivered']]
        self.assertEqual(len(miss), 30)
        turns = sim.turn_alongs(r)
        self.assertGreaterEqual(len(turns), 2)
        self.assertAlmostEqual(miss[0] * sim.SPEED, turns[1] - 100, delta=sim.SPEED + 1)

    def test_turn_alongs_agree_with_geo_turns(self):
        r = _route()
        g = analyze.geo_turns(r)
        self.assertEqual(len(sim.turn_alongs(r)), g['left'] + g['right'] + g['uturn'])
        self.assertGreaterEqual(g['left'] + g['right'], 5)

    def test_jump_80m_left_three_fixes(self):
        d = sim.make_drive(_route(), 'C5')
        ev = d['event']
        for f in d['fixes']:
            e = math.hypot((f['lon'] - f['truth_lon']) * sim.KX, (f['lat'] - f['truth_lat']) * sim.KY)
            if ev['first'] <= f['i'] <= ev['last']:
                self.assertAlmostEqual(e, 80, delta=0.5)
            else:
                self.assertLess(e, 0.5)
        self.assertEqual(ev['last'] - ev['first'], 2)

    def test_stale_repeats_one_fix(self):
        d = sim.make_drive(_route(), 'C6')
        ev = d['event']
        fixes = d['fixes']
        frozen = (fixes[ev['first'] - 1]['lat'], fixes[ev['first'] - 1]['lon'])
        self.assertEqual(ev['last'] - ev['first'], 4)
        for i in range(ev['first'], ev['last'] + 1):
            self.assertEqual((fixes[i]['lat'], fixes[i]['lon']), frozen)
        self.assertNotEqual((fixes[ev['last'] + 1]['lat'], fixes[ev['last'] + 1]['lon']), frozen)

    def test_polyline_roundtrip(self):
        pts = [(53.400001, -2.199698), (53.4012, -2.1991), (53.39, -2.21)]
        back = decode_polyline(sim.encode_polyline(pts), 6)
        for a, b in zip(pts, back):
            self.assertAlmostEqual(a[0], b[0], 6)
            self.assertAlmostEqual(a[1], b[1], 6)


class MetricsTest(unittest.TestCase):
    def _answers(self, drive, fn):
        return {f['i']: fn(f) for f in drive['fixes'] if f['delivered']}

    def test_perfect_tracker(self):
        d = sim.make_drive(_route(), 'C0')
        a = self._answers(d, lambda f: {'lat': f['truth_lat'], 'lon': f['truth_lon']})
        m = metrics.score(_route(), d, a)
        self.assertEqual(m['answered_share'], 1.0)
        self.assertLess(m['err_max_m'], 0.2)
        self.assertEqual(m['off_planned_events'], 0)
        self.assertEqual((m['backward_jumps'], m['forward_teleports']), (0, 0))

    def test_silent_tracker_and_recovery_after_dropout(self):
        d = sim.make_drive(_route(), 'C3')
        ev = d['event']
        # answers only 4 s after the dropout ended, and right from then on
        a = self._answers(d, lambda f: ({'lat': f['truth_lat'], 'lon': f['truth_lon']}
                                        if f['i'] < ev['first'] or f['i'] >= ev['last'] + 1 + 4 else None))
        m = metrics.score(_route(), d, a)
        self.assertTrue(m['event']['recovered'])
        self.assertEqual(m['event']['recovery_s'], 4)
        self.assertAlmostEqual(m['event']['recovery_m'], 4 * sim.SPEED, 1)

    def test_never_recovers(self):
        d = sim.make_drive(_route(), 'C5')
        a = self._answers(d, lambda f: {'lat': f['truth_lat'] + 0.001, 'lon': f['truth_lon']})
        m = metrics.score(_route(), d, a)
        self.assertFalse(m['event']['recovered'])
        self.assertEqual(m['event']['wrong_in_event'], 3)

    def test_off_planned_run_needs_three_fixes(self):
        d = sim.make_drive(_route(), 'C0')

        def ans(f):
            off = 0.0006 if 20 <= f['i'] < 22 or 40 <= f['i'] < 44 else 0   # 2 fixes off, then 4 fixes off (~66 m north)
            return {'lat': f['truth_lat'] + off, 'lon': f['truth_lon']}
        # the route's own north-south legs would hide a northward shift; use the east-west first leg only
        m = metrics.score(_route(), d, self._answers(d, ans))
        self.assertGreaterEqual(m['off_planned_events'], 1)

    def test_teleport_detected(self):
        d = sim.make_drive(_route(), 'C0')
        a = self._answers(d, lambda f: {'lat': f['truth_lat'], 'lon': f['truth_lon']})
        far = sim.Path(_route()).at(sim.Path(_route()).length)
        a[30] = {'lat': sim.to_ll(far[0], far[1])[0], 'lon': sim.to_ll(far[0], far[1])[1]}
        m = metrics.score(_route(), d, a)
        self.assertGreaterEqual(m['forward_teleports'], 1)
        self.assertGreaterEqual(m['backward_jumps'], 1)


if __name__ == '__main__':
    unittest.main()
