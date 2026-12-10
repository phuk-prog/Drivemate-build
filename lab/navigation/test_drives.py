import csv
import tempfile
import unittest
from pathlib import Path

import drives_to_pairs as d


def write_trace(path, n=200, speed=10.0):
    with open(path, 'w', newline='') as fh:
        w = csv.writer(fh)
        w.writerow(['seconds', 'kind', 'lat', 'lon', 'accuracy_m', 'speed_mps', 'bearing', 'match'])
        for i in range(n):
            w.writerow([i, 'FIX', 53.4 + i * 0.00009, -2.2, 8, speed, 0, ''])  # about 10 m per second going north
        w.writerow([n, 'NOTE', 0, 0, 0, 0, 0, ''])


class DriveTest(unittest.TestCase):
    def test_pair_from_a_synthetic_drive(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp, 'x.csv')
            write_trace(f)
            p = d.to_pair(f, 0)
            self.assertEqual(p['set'], 'drive')
            self.assertAlmostEqual(p['actual_s'], 199, delta=1)
            self.assertAlmostEqual(p['actual_m'], 1990, delta=60)
            self.assertAlmostEqual(p['crow_m'], p['actual_m'], delta=10)

    def test_trim_cuts_both_ends(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp, 'x.csv')
            write_trace(f)
            full, cut = d.to_pair(f, 0), d.to_pair(f, 300)
            self.assertLess(cut['actual_m'], full['actual_m'] - 500)
            self.assertGreater(abs(cut['o'][0] - full['o'][0]), 0.002)
            self.assertGreater(abs(cut['d'][0] - full['d'][0]), 0.002)

    def test_too_short_a_drive_is_skipped(self):
        with tempfile.TemporaryDirectory() as tmp:
            f = Path(tmp, 'x.csv')
            write_trace(f, n=30)
            self.assertIsNone(d.to_pair(f, 300))


if __name__ == '__main__':
    unittest.main()
