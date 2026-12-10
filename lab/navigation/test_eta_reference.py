import copy
import unittest

import eta_reference as er

P = er.Proj(53.4)
MODEL = er.MODEL
FF = MODEL['free_flow_factor']


def ll(x, y):
    return list(P.latlon(x, y))


def line(x1, y1, x2, y2, step=100.0):
    n = max(1, int(round(((x2 - x1) ** 2 + (y2 - y1) ** 2) ** 0.5 / step)))
    return [ll(x1 + (x2 - x1) * k / n, y1 + (y2 - y1) * k / n) for k in range(n + 1)]


def index_with(*ways):
    idx = er.WaysIndex(lat0=53.4)
    for coords, tags in ways:
        idx.add_way(coords, tags)
    return idx


class TagTests(unittest.TestCase):
    def test_maxspeed_parsing(self):
        self.assertAlmostEqual(er.parse_maxspeed_mph('30 mph'), 30)
        self.assertAlmostEqual(er.parse_maxspeed_mph('50'), 50 / 1.609344)
        self.assertAlmostEqual(er.parse_maxspeed_mph('30 mph;20 mph'), 20)
        self.assertEqual(er.parse_maxspeed_mph('UK:nsl_single'), 60)
        self.assertIsNone(er.parse_maxspeed_mph('none'))
        self.assertIsNone(er.parse_maxspeed_mph('signals'))
        self.assertIsNone(er.parse_maxspeed_mph(None))

    def test_defaults(self):
        self.assertEqual(er.way_speed_mph({'highway': 'motorway'}), (70, 'default'))
        self.assertEqual(er.way_speed_mph({'highway': 'residential'}), (30, 'default'))
        self.assertEqual(er.way_speed_mph({'highway': 'primary'}), (60, 'default'))
        self.assertEqual(er.way_speed_mph({'highway': 'primary', 'oneway': 'yes'}), (70, 'default'))
        self.assertEqual(er.way_speed_mph({'highway': 'primary', 'lit': 'yes'}), (30, 'default'))
        self.assertEqual(er.way_speed_mph({'highway': 'primary', 'maxspeed': '40 mph'}), (40, 'posted'))

    def test_node_kinds(self):
        self.assertEqual(er.node_kind({'highway': 'traffic_signals'}), 'signal')
        self.assertEqual(er.node_kind({'highway': 'crossing', 'crossing': 'traffic_signals'}), 'crossing_signal')
        self.assertEqual(er.node_kind({'highway': 'crossing', 'crossing': 'zebra'}), 'crossing_zebra')
        self.assertIsNone(er.node_kind({'highway': 'crossing', 'crossing': 'unmarked'}))
        self.assertIsNone(er.node_kind({'highway': 'bus_stop'}))


class ModelTests(unittest.TestCase):
    def test_built_up_3km_is_about_4_to_5_minutes(self):
        idx = index_with((line(0, 0, 3000, 0), {'highway': 'residential', 'maxspeed': '30 mph'}))
        d = er.reference_detail(line(0, 0, 3000, 0, step=37), idx)
        expect = 3000 / (30 * er.MPH * FF)
        self.assertTrue(d['ok'])
        self.assertAlmostEqual(d['seconds'], expect, delta=3)
        self.assertTrue(240 <= d['seconds'] <= 300, d['seconds'])
        self.assertAlmostEqual(d['matched_share'], 1.0, places=3)

    def test_motorway_default_speed(self):
        idx = index_with((line(0, 0, 10000, 0), {'highway': 'motorway'}))
        s = er.reference_seconds(line(0, 0, 10000, 0), idx)
        self.assertAlmostEqual(s, 10000 / (70 * er.MPH * FF), delta=3)
        self.assertLess(s, 400)

    def test_reverse_direction_and_small_offset_match(self):
        idx = index_with((line(0, 0, 2000, 0), {'highway': 'residential'}))
        fwd = er.reference_seconds(line(0, 0, 2000, 0), idx)
        rev = er.reference_seconds(line(2000, 6, 0, 6), idx)  # 6 m off, opposite direction
        self.assertAlmostEqual(fwd, rev, delta=2)

    def test_unmatched_route_is_rejected(self):
        idx = index_with((line(0, 0, 2000, 0), {'highway': 'residential'}))
        far = line(0, 500, 2000, 500)
        d = er.reference_detail(far, idx)
        self.assertFalse(d['ok'])
        self.assertIsNone(er.reference_seconds(far, idx))
        half = line(0, 0, 1000, 0) + line(1000, 400, 2000, 400)[1:]
        self.assertFalse(er.reference_detail(half, idx)['ok'])

    def test_ninety_percent_threshold(self):
        idx = index_with((line(0, 0, 1900, 0), {'highway': 'residential'}))
        d = er.reference_detail(line(0, 0, 2000, 0), idx)  # 95% matched
        self.assertTrue(d['ok'])
        self.assertAlmostEqual(d['matched_share'], 0.95, delta=0.02)

    def test_roundabout_delay_and_speed_cap(self):
        ring = [ll(80 * __import__('math').cos(a / 16 * 2 * 3.14159265), 80 * __import__('math').sin(a / 16 * 2 * 3.14159265))
                for a in range(17)]
        ring[-1] = ring[0]
        idx = index_with((line(-1000, -80, -80, -80), {'highway': 'primary', 'maxspeed': '40 mph'}),
                         (ring, {'highway': 'primary', 'junction': 'roundabout'}))
        # route enters the ring at its west-ish side: follow part of the ring
        route = line(-1000, -80, -80, -80, step=50)
        d = er.reference_detail(route, idx)
        self.assertEqual(d['breakdown']['roundabouts'], 0)
        d2 = er.reference_detail(ring[:6], idx)
        self.assertEqual(d2['breakdown']['roundabouts'], 1)
        self.assertEqual(d2['breakdown']['roundabout_s'], MODEL['delay_s']['roundabout'])

    def test_signal_delay_counted_once_per_cluster(self):
        idx = index_with((line(0, 0, 1000, 0), {'highway': 'residential'}))
        base = er.reference_seconds(line(0, 0, 1000, 0), idx)
        for x in (500, 510):  # two signal nodes of the same junction
            la, lo = P.latlon(x, 1.0)
            idx.add_node(la, lo, 'signal')
        la, lo = P.latlon(700, 30.0)  # too far from the route to count
        idx.add_node(la, lo, 'signal')
        with_sig = er.reference_seconds(line(0, 0, 1000, 0), idx)
        self.assertAlmostEqual(with_sig - base, MODEL['delay_s']['signal'], places=3)

    def _l_route(self, tags2=None, flip=1):
        a = line(0, 0, 500, 0)
        b = line(500, 0, 500, 500 * flip)
        idx = index_with((a, {'highway': 'residential'}), (b, tags2 or {'highway': 'residential'}))
        return idx, line(0, 0, 500, 0, step=20) + line(500, 0, 500, 500 * flip, step=20)[1:]

    def test_turn_penalties_left_right(self):
        # heading east then north is a LEFT turn; then south is a RIGHT turn
        idx, route = self._l_route(flip=1)
        left = er.reference_detail(route, idx)['breakdown']
        self.assertEqual(left['turns'], {'left': 1})
        idx, route = self._l_route(flip=-1)
        right = er.reference_detail(route, idx)['breakdown']
        self.assertEqual(right['turns'], {'right': 1})
        self.assertEqual(right['turn_s'], MODEL['turn_s']['right'])
        self.assertGreater(MODEL['turn_s']['right'], MODEL['turn_s']['left'])

    def test_u_turn(self):
        a = line(0, 0, 500, 0)
        b = line(500, 8, 0, 8)
        idx = index_with((a, {'highway': 'residential'}), (b, {'highway': 'residential'}))
        route = line(0, 0, 500, 0, step=20) + line(500, 0, 500, 8, step=4)[1:] + line(500, 8, 0, 8, step=20)[1:]
        self.assertEqual(er.reference_detail(route, idx)['breakdown']['turns'].get('u_turn'), 1)

    def test_straight_way_change_has_no_turn_penalty(self):
        idx = index_with((line(0, 0, 500, 0), {'highway': 'residential'}),
                         (line(500, 0, 1000, 0), {'highway': 'residential', 'maxspeed': '20 mph'}))
        d = er.reference_detail(line(0, 0, 1000, 0, step=20), idx)
        self.assertEqual(d['breakdown']['turns'], {})

    def test_constants_can_be_tuned_without_code_changes(self):
        idx = index_with((line(0, 0, 1000, 0), {'highway': 'residential'}))
        m2 = copy.deepcopy(MODEL)
        m2['free_flow_factor'] = 1.0
        a = er.reference_seconds(line(0, 0, 1000, 0), idx, MODEL)
        b = er.reference_seconds(line(0, 0, 1000, 0), idx, m2)
        self.assertAlmostEqual(a / b, 1 / FF, places=3)

    def test_empty_geometry(self):
        idx = index_with((line(0, 0, 100, 0), {'highway': 'residential'}))
        self.assertIsNone(er.reference_seconds([], idx))
        self.assertIsNone(er.reference_seconds([[53.4, -2.2]], idx))


if __name__ == '__main__':
    unittest.main()
