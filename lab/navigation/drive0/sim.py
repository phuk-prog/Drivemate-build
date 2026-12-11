"""Virtual car and GPS conditions for drive0.

A car drives one engine's OWN planned route polyline at a constant 13.4 m/s (30 mph), one GPS fix per second,
from the first point. Every GPS problem is defined by distance along the route (fractions of the route length), so
all engines suffer the same event at the same relative place. Random numbers come from fixed seeds, so the noise
is the same for every engine (fix k gets the same random draw whatever the route). Pure python, no engine needed.

Map data used elsewhere in drive0: (c) OpenStreetMap contributors (ODbL)."""
import math
import os
import random
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), '..'))
from analyze import KX, KY, STEP, heading, resample, wrap  # noqa: E402

SPEED = 13.4          # m/s, 30 mph
SEED = 20261211
CONDITIONS = ['C0', 'C1', 'C2', 'C3', 'C4', 'C5', 'C6']
DESCRIPTION = {
    'C0': 'clean: exact positions',
    'C1': 'noise: gaussian sigma 5 m per axis',
    'C2': 'heavy noise: sigma 15 m per axis plus one 40 m outlier per 20 fixes',
    'C3': 'dropout: no fixes for 10 s from 40% of the route',
    'C4': 'dropout across a turn: no fixes for 30 s from 100 m before the second turn',
    'C5': 'jump: 3 fixes at 60% of the route shifted 80 m sideways (left of travel)',
    'C6': 'stale: the fix at 50% of the route repeated for 5 s (frozen GPS)',
}
# What the phone would report as accuracy (metres): honest about the noise it is known to have, blind to jumps.
ACCURACY = {'C0': 5, 'C1': 8, 'C2': 20, 'C3': 5, 'C4': 5, 'C5': 5, 'C6': 5}
SIGMA = {'C1': 5.0, 'C2': 15.0}
BEARING_SIGMA = {'C0': 0.0, 'C1': 5.0, 'C2': 10.0}


def to_xy(lat, lon):
    return lon * KX, lat * KY


def to_ll(x, y):
    return y / KY, x / KX


class Path:
    """A route polyline in local metres with distance-along lookups."""

    def __init__(self, geometry):
        pts = []
        for lat, lon in geometry:
            p = to_xy(lat, lon)
            if not pts or math.hypot(p[0] - pts[-1][0], p[1] - pts[-1][1]) > 0.01:
                pts.append(p)
        if len(pts) < 2:
            raise ValueError('route needs two distinct points')
        self.pts = pts
        self.cum = [0.0]
        for a, b in zip(pts, pts[1:]):
            self.cum.append(self.cum[-1] + math.hypot(b[0] - a[0], b[1] - a[1]))
        self.length = self.cum[-1]

    def at(self, s):
        """(x, y, compass bearing in degrees) at distance s along the route."""
        s = max(0.0, min(self.length, s))
        lo, hi = 1, len(self.cum) - 1
        while lo < hi:
            mid = (lo + hi) // 2
            if self.cum[mid] >= s:
                hi = mid
            else:
                lo = mid + 1
        a, b = self.pts[lo - 1], self.pts[lo]
        seg = self.cum[lo] - self.cum[lo - 1]
        t = (s - self.cum[lo - 1]) / seg if seg else 0.0
        return (a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t,
                (math.degrees(math.atan2(b[0] - a[0], b[1] - a[1])) + 360) % 360)

    def project(self, x, y):
        """(distance along, distance from route) of the nearest point on the route."""
        best = (0.0, float('inf'))
        for i in range(1, len(self.pts)):
            a, b = self.pts[i - 1], self.pts[i]
            dx, dy = b[0] - a[0], b[1] - a[1]
            seg2 = dx * dx + dy * dy
            t = max(0.0, min(1.0, ((x - a[0]) * dx + (y - a[1]) * dy) / seg2)) if seg2 else 0.0
            d = math.hypot(x - (a[0] + dx * t), y - (a[1] + dy * t))
            if d < best[1]:
                best = (self.cum[i - 1] + t * math.sqrt(seg2), d)
        return best


def turn_alongs(geometry, path=None):
    """Distance along the route of each turn found by analyze.geo_turns (same detector, but with positions)."""
    path = path or Path(geometry)
    pts = resample(geometry)
    if len(pts) < 6:
        return []
    heads = [heading(a, b) for a, b in zip(pts, pts[1:])]
    delta = [wrap(b - a) for a, b in zip(heads, heads[1:])]
    out, k = [], 0
    while k < len(delta) - 2:
        if abs(sum(delta[k:k + 3])) >= 40:
            x, y = pts[k + 2]
            out.append(path.project(x, y)[0])
            k += 3
        else:
            k += 1
    return out


def make_drive(geometry, cond, seed=SEED):
    """Fixes for one condition. Returns {'cond', 'fixes', 'event', 'length_m'}.

    fixes: one dict per SECOND of the drive (t = 0, 1, ...) with the true position and, when delivered, the fix the
    phone reports (lat, lon, accuracy, speed, bearing). delivered=False marks a dropout second.
    event: None or {'kind', 'first', 'last'}: first/last fix index inside the event (inclusive)."""
    path = Path(geometry)
    n = int(path.length // SPEED) + 1
    rng = random.Random(f'{seed}-{cond}-noise')
    rng_out = random.Random(f'{seed}-{cond}-outliers')
    sigma, bsigma = SIGMA.get(cond, 0.0), BEARING_SIGMA.get(cond, 0.0)
    outliers = set()
    if cond == 'C2':
        for block in range(n // 20 + 1):
            outliers.add(block * 20 + rng_out.randrange(20))
    out_angle = {i: rng_out.uniform(0, 2 * math.pi) for i in sorted(outliers)}
    ev = None
    if cond == 'C3':
        first = int(math.ceil(0.4 * path.length / SPEED))
        ev = {'kind': 'dropout', 'first': first, 'last': first + 9}
    elif cond == 'C4':
        turns = turn_alongs(geometry, path)
        s0 = max(0.0, (turns[1] if len(turns) > 1 else 0.5 * path.length) - 100.0)
        first = int(math.ceil(s0 / SPEED))
        ev = {'kind': 'dropout', 'first': first, 'last': first + 29}
    elif cond == 'C5':
        first = int(math.ceil(0.6 * path.length / SPEED))
        ev = {'kind': 'jump', 'first': first, 'last': first + 2}
    elif cond == 'C6':
        first = int(math.ceil(0.5 * path.length / SPEED))
        ev = {'kind': 'stale', 'first': first + 1, 'last': first + 5}
    fixes, frozen = [], None
    for i in range(n):
        s = min(i * SPEED, path.length)
        tx, ty, brg = path.at(s)
        gx, gy, gb = rng.gauss(0, 1), rng.gauss(0, 1), rng.gauss(0, 1)  # drawn for every i: stable alignment
        x, y = tx + gx * sigma, ty + gy * sigma
        b = (brg + gb * bsigma) % 360
        if i in outliers:
            x, y = tx + 40 * math.cos(out_angle[i]), ty + 40 * math.sin(out_angle[i])
        delivered = True
        if ev and ev['kind'] == 'dropout' and ev['first'] <= i <= ev['last']:
            delivered = False
        if ev and ev['kind'] == 'jump' and ev['first'] <= i <= ev['last']:
            x, y = tx + 80 * math.sin(math.radians(brg - 90)), ty + 80 * math.cos(math.radians(brg - 90))
        if ev and ev['kind'] == 'stale':
            if i == ev['first'] - 1:
                frozen = (x, y, b)
            if ev['first'] <= i <= ev['last']:
                x, y, b = frozen
        lat, lon = to_ll(x, y)
        tlat, tlon = to_ll(tx, ty)
        fixes.append({'i': i, 't': i, 'delivered': delivered, 'lat': round(lat, 7), 'lon': round(lon, 7),
                      'accuracy': ACCURACY[cond], 'speed': SPEED, 'bearing': round(b, 1),
                      'truth_lat': round(tlat, 7), 'truth_lon': round(tlon, 7), 'truth_along': round(s, 2)})
    return {'cond': cond, 'fixes': fixes, 'event': ev, 'length_m': round(path.length, 1)}


def encode_polyline(points, precision=6):
    """Google polyline encoding of [(lat, lon), ...] (OSRM polyline6 coordinates)."""
    f, out, plat, plon = 10 ** precision, [], 0, 0
    for lat, lon in points:
        for cur, prev in ((round(lat * f), plat), (round(lon * f), plon)):
            d = cur - prev
            d = ~(d << 1) if d < 0 else d << 1
            while d >= 0x20:
                out.append(chr((0x20 | (d & 0x1F)) + 63))
                d >>= 5
            out.append(chr(d + 63))
        plat, plon = round(lat * f), round(lon * f)
    return ''.join(out)
