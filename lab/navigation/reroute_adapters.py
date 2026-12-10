"""Heading-aware route queries for the reroute lab: route(o, d, heading=None) -> (distance_m, duration_s).

Kept apart from adapters.py (which normalises whole routes) because a reroute needs only totals and the
start heading. The base URLs match adapters.py. Heading semantics differ by engine and are documented in
RECOVERY.md: OSRM and Valhalla restrict the start snap to roads within +-60 degrees of the heading, GraphHopper
(flexible mode, CH disabled for these queries) adds a 300 s penalty for starting against it."""
import json
import urllib.request

TOLERANCE = 60


def _get(url, timeout=60):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return json.loads(r.read())


def _post(url, body, timeout=60):
    req = urllib.request.Request(url, json.dumps(body).encode(), {'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read())


class Osrm:
    def __init__(self, base='http://localhost:5000'):
        self.base = base

    def route(self, o, d, heading=None):
        url = (f'{self.base}/route/v1/driving/{o[1]},{o[0]};{d[1]},{d[0]}?overview=false&steps=false')
        if heading is not None:
            url += f'&bearings={round(heading) % 360},{TOLERANCE};'
        data = _get(url)
        if data.get('code') != 'Ok':
            raise ValueError(data.get('code', 'error'))
        r = data['routes'][0]
        return r['distance'], r['duration']

    def version(self):
        try:
            _get(f'{self.base}/nearest/v1/driving/-2.15,53.4')
            return 'osrm-backend ghcr.io latest'
        except Exception:
            return ''


class Valhalla:
    def __init__(self, base='http://localhost:8002'):
        self.base = base

    def route(self, o, d, heading=None):
        first = {'lat': o[0], 'lon': o[1]}
        if heading is not None:
            first.update(heading=round(heading) % 360, heading_tolerance=TOLERANCE)
        data = _post(f'{self.base}/route', {'locations': [first, {'lat': d[0], 'lon': d[1]}], 'costing': 'auto'})
        s = data['trip']['summary']
        return s['length'] * 1000.0, s['time']

    def version(self):
        try:
            return _get(f'{self.base}/status').get('version', '')
        except Exception:
            return ''


class GraphHopper:
    def __init__(self, base='http://localhost:8989'):
        self.base = base

    def route(self, o, d, heading=None):
        url = (f'{self.base}/route?point={o[0]},{o[1]}&point={d[0]},{d[1]}&profile=car'
               '&instructions=false&calc_points=false&locale=en')
        if heading is not None:
            url += f'&heading={round(heading) % 360}&heading=NaN&ch.disable=true'  # heading needs flexible mode
        data = _get(url)
        if 'paths' not in data:
            raise ValueError(data.get('message', 'error'))
        p = data['paths'][0]
        return p['distance'], p['time'] / 1000.0

    def version(self):
        try:
            return _get(f'{self.base}/info').get('version', '')
        except Exception:
            return ''


ENGINES = {'osrm': Osrm, 'valhalla': Valhalla, 'graphhopper': GraphHopper}
