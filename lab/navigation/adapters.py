"""One adapter per routing engine. Each returns the same normalised dict for a start/end pair:

  ok, error, ms (client round trip), distance_m, duration_s, geometry [[lat, lon], ...],
  steps (instruction count), left, right, straight, uturn, roundabouts, ramps (turn counts),
  named_steps, exit_numbers, lane_steps, text_steps (how much detail the instructions carry)."""
import json
import time
import urllib.error
import urllib.request


def _get(url, timeout=60):
    with urllib.request.urlopen(url, timeout=timeout) as r:
        return json.loads(r.read())


def _post(url, body, timeout=60):
    req = urllib.request.Request(url, json.dumps(body).encode(), {'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read())


def _blank():
    return {'steps': 0, 'left': 0, 'right': 0, 'straight': 0, 'uturn': 0, 'roundabouts': 0, 'ramps': 0,
            'named_steps': 0, 'exit_numbers': 0, 'lane_steps': 0, 'text_steps': 0}


def decode_polyline(text, precision):
    out, i, lat, lon, f = [], 0, 0, 0, 10.0 ** precision
    while i < len(text):
        for axis in (0, 1):
            shift = result = 0
            while True:
                b = ord(text[i]) - 63
                i += 1
                result |= (b & 0x1F) << shift
                shift += 5
                if b < 0x20:
                    break
            delta = ~(result >> 1) if result & 1 else result >> 1
            if axis == 0:
                lat += delta
            else:
                lon += delta
        out.append([lat / f, lon / f])
    return out


class Osrm:
    name = 'osrm'

    def __init__(self, base='http://localhost:5000'):
        self.base = base

    def route(self, o, d):
        url = (f'{self.base}/route/v1/driving/{o[1]},{o[0]};{d[1]},{d[0]}'
               '?overview=full&geometries=geojson&steps=true&annotations=false')
        data = _get(url)
        if data.get('code') != 'Ok':
            raise ValueError(data.get('code', 'error'))
        r = data['routes'][0]
        c = _blank()
        for leg in r['legs']:
            for s in leg['steps']:
                m = s['maneuver']
                typ, mod = m.get('type'), m.get('modifier', '')
                if typ in ('depart', 'arrive'):
                    continue
                c['steps'] += 1
                if s.get('name') or s.get('ref'):
                    c['named_steps'] += 1
                if any('lanes' in i for i in s.get('intersections', [])):
                    c['lane_steps'] += 1
                if typ in ('roundabout', 'rotary'):
                    c['roundabouts'] += 1
                    if m.get('exit'):
                        c['exit_numbers'] += 1
                elif typ in ('roundabout turn', 'exit roundabout', 'exit rotary'):
                    pass
                elif typ in ('on ramp', 'off ramp'):
                    c['ramps'] += 1
                elif 'uturn' in mod:
                    c['uturn'] += 1
                elif 'left' in mod:
                    c['left'] += 1
                elif 'right' in mod:
                    c['right'] += 1
                else:
                    c['straight'] += 1
        c.update(distance_m=r['distance'], duration_s=r['duration'],
                 geometry=[[y, x] for x, y in r['geometry']['coordinates']])
        return c

    def version(self):
        try:
            return _get(f'{self.base}/nearest/v1/driving/-2.15,53.4').get('code', '')
        except Exception:
            return ''


class Valhalla:
    name = 'valhalla'
    LEFT = {13, 14, 15, 16}
    RIGHT = {9, 10, 11, 12}
    RAMP = {17, 18, 19, 20, 21}
    ROUNDABOUT = {26}
    UTURN = {12, 13}

    def __init__(self, base='http://localhost:8002'):
        self.base = base

    def route(self, o, d):
        body = {'locations': [{'lat': o[0], 'lon': o[1]}, {'lat': d[0], 'lon': d[1]}], 'costing': 'auto',
                'directions_options': {'units': 'kilometers', 'language': 'en-US'}}
        data = _post(f'{self.base}/route', body)
        trip = data['trip']
        c = _blank()
        shape = []
        for leg in trip['legs']:
            shape += decode_polyline(leg['shape'], 6)
            for m in leg['maneuvers']:
                t = m.get('type', 0)
                if t in (0, 1, 2, 3, 4, 5, 6):
                    continue
                c['steps'] += 1
                if m.get('street_names') or m.get('begin_street_names'):
                    c['named_steps'] += 1
                if m.get('instruction'):
                    c['text_steps'] += 1
                if t in self.ROUNDABOUT:
                    c['roundabouts'] += 1
                    if m.get('roundabout_exit_count'):
                        c['exit_numbers'] += 1
                elif t in self.RAMP:
                    c['ramps'] += 1
                elif t in self.UTURN:
                    c['uturn'] += 1
                elif t in self.LEFT:
                    c['left'] += 1
                elif t in self.RIGHT:
                    c['right'] += 1
                else:
                    c['straight'] += 1
        s = trip['summary']
        c.update(distance_m=s['length'] * 1000.0, duration_s=s['time'], geometry=shape)
        return c

    def version(self):
        try:
            return _get(f'{self.base}/status').get('version', '')
        except Exception:
            return ''


class GraphHopper:
    name = 'graphhopper'
    LEFT = {-3, -2, -1}
    RIGHT = {1, 2, 3}

    def __init__(self, base='http://localhost:8989'):
        self.base = base

    def route(self, o, d):
        url = (f'{self.base}/route?point={o[0]},{o[1]}&point={d[0]},{d[1]}&profile=car'
               '&instructions=true&points_encoded=false&locale=en')
        data = _get(url)
        if 'paths' not in data:
            raise ValueError(data.get('message', 'error'))
        p = data['paths'][0]
        c = _blank()
        for i in p['instructions']:
            sign = i.get('sign', 0)
            if sign in (4, 5):
                continue
            c['steps'] += 1
            if i.get('street_name'):
                c['named_steps'] += 1
            if i.get('text'):
                c['text_steps'] += 1
            if sign == 6:
                c['roundabouts'] += 1
                if i.get('exit_number'):
                    c['exit_numbers'] += 1
            elif sign in (-98, -8, 8):
                c['uturn'] += 1
            elif sign in self.LEFT:
                c['left'] += 1
            elif sign in self.RIGHT:
                c['right'] += 1
            else:
                c['straight'] += 1
        c.update(distance_m=p['distance'], duration_s=p['time'] / 1000.0,
                 geometry=[[y, x] for x, y in p['points']['coordinates']])
        return c

    def version(self):
        try:
            return _get(f'{self.base}/info').get('version', '')
        except Exception:
            return ''


ADAPTERS = {'osrm': Osrm, 'valhalla': Valhalla, 'graphhopper': GraphHopper}


def timed(adapter, o, d):
    t = time.perf_counter()
    try:
        c = adapter.route(o, d)
        c.update(ok=True, error='')
    except (urllib.error.URLError, ValueError, KeyError, OSError) as exc:
        c = {'ok': False, 'error': str(exc)[:120]}
    c['ms'] = round((time.perf_counter() - t) * 1000, 2)
    return c
