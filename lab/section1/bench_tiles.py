#!/usr/bin/env python3
"""Section 1 benchmark: open time, size and random tile reads for MBTiles and PMTiles archives.

  bench_tiles.py NAME PATH [--sample N] [--seed S] [--grid-max-zoom Z] > result.json

MBTiles: tile coordinates are sampled from the archive itself.
PMTiles: pass --coords-from-mbtiles FILE to read exactly the same tiles as an MBTiles archive of the same
data, or --grid-max-zoom Z to probe every tile of zoom 0..Z (for archives without a twin).
Reads are timed twice over the same tiles: pass 1 (first touch) and pass 2 (warm). The operating system page
cache cannot be dropped on a CI runner, so pass 1 is "first touch", not a guaranteed cold read."""
import argparse
import json
import os
import random
import resource
import sqlite3
import statistics
import sys
import time


def pct(values, p):
    if not values:
        return None
    values = sorted(values)
    return values[min(len(values) - 1, int(round(p / 100 * (len(values) - 1))))]


def timings(read, coords):
    out, hit, size = [], 0, 0
    for z, x, y in coords:
        t = time.perf_counter()
        data = read(z, x, y)
        out.append((time.perf_counter() - t) * 1000)
        if data:
            hit += 1
            size += len(data)
    return {'p50_ms': round(pct(out, 50), 4), 'p95_ms': round(pct(out, 95), 4),
            'mean_ms': round(statistics.fmean(out), 4), 'tiles_found': hit, 'tile_bytes': size}


def mbtiles_coords(path, sample, seed):
    con = sqlite3.connect(f'file:{path}?mode=ro', uri=True)
    rows = con.execute('SELECT zoom_level, tile_column, tile_row FROM tiles').fetchall()
    con.close()
    rng = random.Random(seed)
    picked = rng.sample(rows, min(sample, len(rows)))
    return [(z, x, (1 << z) - 1 - r) for z, x, r in picked], len(rows)


def bench_mbtiles(path, sample, seed):
    t = time.perf_counter()
    con = sqlite3.connect(f'file:{path}?mode=ro', uri=True)
    con.execute('SELECT name, value FROM metadata').fetchall()
    open_ms = (time.perf_counter() - t) * 1000
    coords, total = mbtiles_coords(path, sample, seed)

    def read(z, x, y):
        row = con.execute('SELECT tile_data FROM tiles WHERE zoom_level=? AND tile_column=? AND tile_row=?',
                          (z, x, (1 << z) - 1 - y)).fetchone()
        return row[0] if row else None
    return open_ms, total, coords, read, con.close


def bench_pmtiles(path, coords_from, grid_max_zoom, sample, seed):
    from pmtiles.reader import MmapSource, Reader
    t = time.perf_counter()
    f = open(path, 'rb')
    reader = Reader(MmapSource(f))
    header = reader.header()
    open_ms = (time.perf_counter() - t) * 1000
    if coords_from:
        coords, _ = mbtiles_coords(coords_from, sample, seed)
    else:
        coords = [(z, x, y) for z in range(grid_max_zoom + 1) for x in range(1 << z) for y in range(1 << z)]
        random.Random(seed).shuffle(coords)
        coords = coords[:sample]
    return open_ms, header.get('tile_entries_count'), coords, reader.get, f.close


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('name')
    ap.add_argument('path')
    ap.add_argument('--sample', type=int, default=3000)
    ap.add_argument('--seed', type=int, default=20261210)
    ap.add_argument('--coords-from-mbtiles')
    ap.add_argument('--grid-max-zoom', type=int, default=6)
    args = ap.parse_args()
    size = os.path.getsize(args.path)
    if args.path.endswith('.mbtiles'):
        open_ms, total, coords, read, close = bench_mbtiles(args.path, args.sample, args.seed)
        fmt = 'mbtiles'
    else:
        open_ms, total, coords, read, close = bench_pmtiles(
            args.path, args.coords_from_mbtiles, args.grid_max_zoom, args.sample, args.seed)
        fmt = 'pmtiles'
    first, warm = timings(read, coords), timings(read, coords)
    close()
    result = {'name': args.name, 'format': fmt, 'file_bytes': size, 'tile_count': total,
              'bytes_per_tile': round(size / total, 1) if total else None, 'open_ms': round(open_ms, 3),
              'sample': len(coords), 'first_touch': first, 'warm': warm,
              'peak_rss_mb': round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024, 1)}
    json.dump(result, sys.stdout, indent=1)
    print()


if __name__ == '__main__':
    main()
