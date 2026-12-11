import unittest

import sim  # noqa: F401
import select_pair as sp


def zig(n_turns):
    """A route with about n_turns right-angle corners, ~1.2 km long (lat, lon)."""
    pts, lat, lon = [(53.4, -2.2)], 53.4, -2.2
    for k in range(n_turns + 1):
        dx, dy = (200, 0) if k % 2 == 0 else (0, 200 * (1 if k % 4 == 1 else -1))
        for _ in range(8):
            lon += dx / 8 / sim.KX
            lat += dy / 8 / sim.KY
            pts.append((lat, lon))
    return pts


def row(i, geometry, ok=True):
    import sim as s
    return {'id': i, 'ok': ok, 'distance_m': s.Path(geometry).length, 'geometry': geometry}


class SelectTest(unittest.TestCase):
    def test_rule(self):
        pairs = [{'id': 'pack-a', 'set': 'pack', 'crow_m': 800}, {'id': 'pack-b', 'set': 'pack', 'crow_m': 800},
                 {'id': 'pack-c', 'set': 'pack', 'crow_m': 1500}, {'id': 'gm-0', 'set': 'gm', 'crow_m': 800},
                 {'id': 'pack-d', 'set': 'pack', 'crow_m': 700}]
        good, flat = zig(5), zig(1)
        rows = [{'pack-a': row('pack-a', flat),                      # too few turns
                 'pack-b': row('pack-b', good), 'pack-c': row('pack-c', good), 'gm-0': row('gm-0', good),
                 'pack-d': row('pack-d', good)} for _ in range(4)]
        rows[2]['pack-d'] = row('pack-d', good, ok=False)           # one engine failed it
        best, ok = sp.choose(pairs, rows)
        self.assertEqual((best, ok), ('pack-b', ['pack-b']))


if __name__ == '__main__':
    unittest.main()
