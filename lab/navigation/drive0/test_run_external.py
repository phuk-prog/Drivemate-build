"""Plumbing test of run_external.py against a mock server that speaks just enough of each engine's HTTP API
(response shapes as documented by OSRM, Valhalla and GraphHopper). It proves the request building, parsing, scoring
and output file, not the engines."""
import json
import math
import os
import re
import tempfile
import threading
import unittest
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer

import sim  # noqa: F401
import run_external as rx
from adapters import decode_polyline

LAT0, LON0 = 53.4, -2.2
ROUTE = [[LAT0, LON0 + 0.0005 * k] for k in range(0, 24)] + [[LAT0 + 0.0004 * k, LON0 + 0.0115] for k in range(1, 20)] \
    + [[LAT0 + 0.0076, LON0 + 0.0115 - 0.0005 * k] for k in range(1, 14)]


def snap(path, lat, lon):
    x, y = sim.to_xy(lat, lon)
    along, _ = path.project(x, y)
    px, py, _b = path.at(along)
    return sim.to_ll(px, py)


class Handler(BaseHTTPRequestHandler):
    path_obj = sim.Path(ROUTE)

    def log_message(self, *a):
        pass

    def send(self, obj):
        body = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        return self.rfile.read(int(self.headers.get('Content-Length', 0)))

    def do_GET(self):
        u = self.path
        p = self.path_obj
        if u.startswith('/nearest') or u == '/status' or u == '/info':
            return self.send({'code': 'Ok', 'version': 'mock'})
        if u.startswith('/route/v1/driving/'):
            return self.send({'code': 'Ok', 'routes': [{'distance': p.length, 'duration': p.length / 12, 'legs': [{'steps': [
                {'maneuver': {'type': 'turn', 'modifier': 'left'}, 'name': 'x', 'intersections': []}]}],
                'geometry': {'coordinates': [[lo, la] for la, lo in ROUTE]}}]})
        if u.startswith('/match/v1/driving/'):
            m = re.match(r'/match/v1/driving/polyline6\(([^)]*)\)\?(.*)', urllib.parse.unquote(u))
            pts = decode_polyline(m.group(1), 6)
            q = urllib.parse.parse_qs(m.group(2))
            assert len(q['timestamps'][0].split(';')) == len(pts) == len(q['radiuses'][0].split(';'))
            tps = []
            for la, lo in pts:
                sla, slo = snap(p, la, lo)
                far = math.hypot(*(a - b for a, b in zip(sim.to_xy(la, lo), sim.to_xy(sla, slo)))) > 50
                tps.append(None if far else {'location': [slo, sla]})
            return self.send({'code': 'Ok', 'tracepoints': tps, 'matchings': []})
        if u.startswith('/route?point='):
            return self.send({'paths': [{'distance': p.length, 'time': p.length / 12 * 1000, 'instructions': [
                {'sign': -2, 'street_name': 'x', 'text': 't'}],
                'points': {'coordinates': [[lo, la] for la, lo in ROUTE]}}]})
        self.send_error(404)

    def do_POST(self):
        p = self.path_obj
        raw = self.body()
        if self.path == '/route':
            from sim import encode_polyline
            return self.send({'trip': {'summary': {'length': p.length / 1000, 'time': p.length / 12}, 'legs': [{
                'shape': encode_polyline(ROUTE), 'maneuvers': [{'type': 15, 'instruction': 'x', 'street_names': ['a']}]}]}})
        if self.path == '/trace_attributes':
            req = json.loads(raw)
            mps = []
            for s in req['shape']:
                sla, slo = snap(p, s['lat'], s['lon'])
                mps.append({'lat': sla, 'lon': slo, 'type': 'matched'})
            return self.send({'matched_points': mps})
        if self.path.startswith('/match?'):
            pts = re.findall(rb'lat="([^"]+)" lon="([^"]+)"', raw)
            wpts, last = [], None
            for la, lo in pts[::2]:  # like GraphHopper: it drops every other fix
                sla, slo = snap(p, float(la), float(lo))
                wpts.append({'x': slo, 'y': sla})
            return self.send({'diary': {'entries': [{'links': [{'wpts': wpts[:len(wpts) // 2]},
                                                              {'wpts': wpts[len(wpts) // 2:]}]}]}})
        self.send_error(404)


class RunExternalTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = HTTPServer(('127.0.0.1', 0), Handler)
        cls.base = f'http://127.0.0.1:{cls.srv.server_port}'
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        rx.RUNS, rx.WARMUP = 3, 1

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()

    def run_engine(self, engine):
        with tempfile.TemporaryDirectory() as tmp:
            sc = os.path.join(tmp, 's.json')
            json.dump({'pair': {'id': 'p', 'o': ROUTE[0], 'd': ROUTE[-1]}, 'seed': 1}, open(sc, 'w'))
            import sys
            old = sys.argv
            sys.argv = ['run_external.py', engine, sc, tmp, self.base]
            try:
                rx.main()
            finally:
                sys.argv = old
            return json.load(open(os.path.join(tmp, f'drive0_{engine}.json')))

    def test_all_three_engines(self):
        for engine in ('osrm', 'valhalla', 'graphhopper'):
            r = self.run_engine(engine)
            self.assertEqual(set(r['conditions']), set(sim.CONDITIONS))
            c0 = r['conditions']['C0']
            self.assertEqual(c0['error'], '', engine)
            self.assertLess(c0['err_p95_m'], 1.0, engine)
            self.assertIn('plan_minus_overhead_p50_ms', r['speed'])
            self.assertGreater(r['conditions']['C3']['fixes_delivered'], 50)
        gh = self.run_engine('graphhopper')['conditions']['C0']
        self.assertLess(gh['answered_share'], 0.7)   # the mock drops every other fix: they count as no answer
        self.assertGreater(gh['answered_share'], 0.3)

    def test_align_is_monotone(self):
        fixes = [{'i': k, 'lat': 53.4, 'lon': -2.2 + 0.0002 * k} for k in range(10)]
        wpts = [(-2.2 + 0.0002 * k, 53.4) for k in (1, 4, 5, 9)]
        self.assertEqual(rx.align(fixes, wpts), {1: 0, 4: 1, 5: 2, 9: 3})


if __name__ == '__main__':
    unittest.main()
