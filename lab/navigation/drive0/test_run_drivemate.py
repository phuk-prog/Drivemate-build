import json
import os
import tempfile
import unittest

import sim  # noqa: F401
import run_drivemate as rd
from test_run_external import ROUTE


class DriveMateScoreTest(unittest.TestCase):
    def test_score_with_synthetic_replay(self):
        scenario = {'seed': 3}
        route = {'route_geometry': ROUTE, 'distance_m': 1500.0, 'duration_s': 120.0, 'version': 'v', 'objective': 'o',
                 'pair': 'p', 'cold_ms': 20.0, 'runs_ms': [1.0 + 0.01 * k for k in range(50)]}
        drives = rd.make_fixes(scenario, route)
        tracks = {}
        for c, d in drives.items():
            tracks[c] = []
            for f in d['fixes']:
                if not f['delivered']:
                    continue
                ok = f['i'] % 10 != 0  # every tenth fix unanswered
                tracks[c].append({'i': f['i'], 'answered': ok, 'confident': ok, 'held': False, 'reason': 'MATCHED',
                                  'reacquired': False, 'along_m': f['truth_along'], 'off_m': 1.0,
                                  'off_route': c == 'C5' and f['i'] > 80, 'lost_match': False,
                                  'reroute_request': False, 'lat': f['truth_lat'], 'lon': f['truth_lon']})
        r = rd.score(scenario, route, drives, tracks)
        c0 = r['conditions']['C0']
        self.assertAlmostEqual(c0['answered_share'], 0.9, delta=0.02)
        self.assertLess(c0['err_max_m'], 0.5)
        self.assertEqual(c0['drivemate']['reroute_requests'], 0)
        self.assertGreater(r['conditions']['C5']['drivemate']['off_route_fixes'], 0)
        self.assertEqual(r['conditions']['C5']['drivemate']['off_route_episodes'], 1)
        self.assertEqual(r['speed']['plan_geometry_only_ms']['n'], 50)
        json.dumps(r)


if __name__ == '__main__':
    unittest.main()
