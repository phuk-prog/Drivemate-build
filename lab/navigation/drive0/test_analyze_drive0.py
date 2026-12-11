import unittest

import sim  # noqa: F401
import analyze_drive0 as ad
import metrics
from test_run_external import ROUTE


def fake(engine, shift=0.0):
    geometry = [[la + shift, lo] for la, lo in ROUTE]
    conds = {}
    for c in sim.CONDITIONS:
        drive = sim.make_drive(geometry, c, 5)
        answers = {f['i']: {'lat': f['truth_lat'], 'lon': f['truth_lon'], 'confident': True, 'held': False}
                   for f in drive['fixes'] if f['delivered']}
        m = metrics.score(geometry, drive, answers)
        m.update(error='', description=sim.DESCRIPTION[c], match_ms=1.0)
        if engine == 'drivemate':
            m['drivemate'] = {'reroute_requests': 1, 'off_route_fixes': 4, 'first_reroute_request_fix': 9}
        conds[c] = m
    speed = {'plan_with_instructions_ms': {'p50': 5.0, 'p95': 7.0, 'min': 4.0, 'max': 9.0},
             'plan_geometry_only_ms': {'p50': 3.0, 'p95': 4.0, 'min': 2.0, 'max': 6.0},
             'http_overhead_ms': {'p50': 1.0}, 'plan_minus_overhead_p50_ms': 4.0, 'geometry_minus_overhead_p50_ms': 2.0}
    if engine == 'drivemate':
        speed = {'plan_geometry_only_ms': {'p50': 1.0, 'p95': 2.0, 'min': 0.5, 'max': 3.0}, 'cold_first_plan_ms': 50,
                 'http_overhead_ms': None}
    return {'engine': engine, 'version': 'v', 'objective': 'o', 'matching': 'm', 'speed': speed, 'conditions': conds,
            'route': {'distance_m': 1500 + shift * 1e5, 'duration_s': 100, 'geo_turns': {'left': 1, 'right': 2, 'uturn': 0},
                      'geo_turns_total': 3, 'steps': None},
            'route_geometry': geometry}


class ReportTest(unittest.TestCase):
    def test_report_builds(self):
        data = {e: fake(e, 0.0001 * k) for k, e in enumerate(ad.ORDER)}
        text = ad.build(data, None, '2026-12-11')
        for needle in ('## Routing speed', '### C4', 'Road overlap', 'Caveats', 'DriveMate', 'reroute'):
            self.assertIn(needle, text)
        self.assertNotIn('route_geometry', text)

    def test_missing_engine_is_skipped(self):
        data = {e: fake(e) for e in ('osrm', 'drivemate')}
        self.assertIn('OSRM', ad.build(data, None))


if __name__ == '__main__':
    unittest.main()
