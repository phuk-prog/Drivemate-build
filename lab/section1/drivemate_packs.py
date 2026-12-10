#!/usr/bin/env python3
"""Measure the DriveMate map assets that the app build produced (after tools/prepare_*.py have run).

Prints JSON: size of every file under app/src/main/assets, the dmtiles manifests, and totals."""
import json
import sys
from pathlib import Path

ASSETS = Path('app/src/main/assets')


def tree(path):
    return sum(p.stat().st_size for p in path.rglob('*') if p.is_file()) if path.is_dir() else 0


def main():
    if not ASSETS.is_dir():
        sys.exit('no assets folder: run the prepare scripts first')
    entries = []
    for p in sorted(ASSETS.iterdir()):
        entries.append({'name': p.name, 'kind': 'dir' if p.is_dir() else 'file',
                        'bytes': tree(p) if p.is_dir() else p.stat().st_size,
                        'files': sum(1 for _ in p.rglob('*') if _.is_file()) if p.is_dir() else 1})
    manifests = {}
    for m in ASSETS.rglob('manifest.json'):
        try:
            data = json.loads(m.read_text(encoding='utf-8'))
        except Exception as exc:
            data = {'error': str(exc)}
        manifests[m.parent.name] = {k: data[k] for k in list(data)[:12]} if isinstance(data, dict) else {}
    json.dump({'assets': entries, 'total_bytes': sum(e['bytes'] for e in entries), 'manifests': manifests},
              sys.stdout, indent=1, default=str)
    print()


if __name__ == '__main__':
    main()
