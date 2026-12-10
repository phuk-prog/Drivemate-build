#!/usr/bin/env python3
"""Sizes of the packs other projects ship for the area, read from HTTP HEAD (nothing is downloaded).

Areas are approximate published land areas in km2 and are only used for a bytes-per-km2 comparison."""
import json
import sys
import urllib.request

PACKS = [
    # name, url, covers, approximate area km2
    ('OsmAnd OBF (North West England)',
     'https://download.osmand.net/download?standard=yes&file=Gb_england_north-west-england_europe_2.obf.zip',
     'North West England', 14165),
    ('Mapsforge (England)', 'https://download.mapsforge.org/maps/v5/europe/united-kingdom/england.map',
     'England', 130279),
    ('Mapsforge (Great Britain)', 'https://download.mapsforge.org/maps/v5/europe/great-britain.map',
     'Great Britain', 229848),
    ('OSM PBF source (Greater Manchester)',
     'https://download.geofabrik.de/europe/united-kingdom/england/greater-manchester-latest.osm.pbf',
     'Greater Manchester', 1276),
    ('OSM PBF source (England)',
     'https://download.geofabrik.de/europe/united-kingdom/england-latest.osm.pbf', 'England', 130279),
]


def head(url):
    req = urllib.request.Request(url, method='HEAD', headers={'User-Agent': 'DriveMateLab/1'})
    with urllib.request.urlopen(req, timeout=60) as r:
        return int(r.headers.get('Content-Length') or 0)


def main():
    out = []
    for name, url, covers, area in PACKS:
        try:
            size = head(url)
        except Exception as exc:  # report, do not hide
            out.append({'name': name, 'url': url, 'error': str(exc)})
            continue
        out.append({'name': name, 'url': url, 'covers': covers, 'area_km2_approx': area, 'bytes': size,
                    'bytes_per_km2': round(size / area)})
    json.dump(out, sys.stdout, indent=1)
    print()


if __name__ == '__main__':
    main()
