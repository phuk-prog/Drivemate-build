#!/usr/bin/env python3
"""collect.py [OUT_DIR]: download the newest successful result artifacts of every lab workflow and score them.

Uses the gh CLI (already logged in). For each workflow it takes the latest successful run on main, downloads
its artifacts into OUT_DIR/<artifact>/ and then runs scoreboard.py over OUT_DIR. Missing artifacts are listed,
not fatal, so a half-finished baseline still produces a scoreboard (with NO-DATA where files are missing).
Prints the scoreboard markdown and one machine line:  SCOREBOARD goal_met=<bool> behind=<metrics,...>"""
import json
import subprocess
import sys
from pathlib import Path

REPO = 'phuk-prog/Drivemate-build'
WORKFLOWS = {
    'nav-lab.yml': ['nav-osrm', 'nav-valhalla', 'nav-graphhopper'],
    'nav-drivemate.yml': ['nav-drivemate'],
    'nav-emulator.yml': ['nav-emulator'],
    'nav-reroute.yml': ['nav-reroute-osrm', 'nav-reroute-valhalla', 'nav-reroute-graphhopper'],
    'nav-eta-reference.yml': ['nav-eta-reference'],
}


def gh(*args):
    return subprocess.run(['gh', *args], capture_output=True, text=True, timeout=300)


def latest_success(workflow):
    r = gh('run', 'list', '-R', REPO, '--workflow', workflow, '--branch', 'main', '--status', 'success',
           '--limit', '1', '--json', 'databaseId,headSha,createdAt')
    rows = json.loads(r.stdout or '[]')
    return rows[0] if rows else None


def main():
    out = Path(sys.argv[1] if len(sys.argv) > 1 else 'results-collected')
    out.mkdir(parents=True, exist_ok=True)
    missing, used = [], []
    for workflow, artifacts in WORKFLOWS.items():
        run = latest_success(workflow)
        if not run:
            missing.append(f'{workflow}: no successful run')
            continue
        for name in artifacts:
            r = gh('run', 'download', str(run['databaseId']), '-R', REPO, '-n', name, '-D', str(out / name))
            (used if r.returncode == 0 else missing).append(
                f"{workflow} run {run['databaseId']} ({run['createdAt']}) -> {name}"
                + ('' if r.returncode == 0 else ': ' + r.stderr.strip()[:80]))
    here = Path(__file__).parent
    subprocess.run([sys.executable, str(here / 'scoreboard.py'), str(out), '--out-json', str(out / 'scoreboard.json'),
                    '--out-md', str(out / 'scoreboard.md')], check=False)
    print((out / 'scoreboard.md').read_text(encoding='utf-8') if (out / 'scoreboard.md').exists() else 'no scoreboard')
    print('\nSources used:\n' + '\n'.join(f'  {u}' for u in used))
    if missing:
        print('Missing:\n' + '\n'.join(f'  {m}' for m in missing))
    try:
        board = json.loads((out / 'scoreboard.json').read_text(encoding='utf-8'))
        metrics = board.get('metrics', board)
        behind = [k for k, v in (metrics.items() if isinstance(metrics, dict) else [])
                  if isinstance(v, dict) and v.get('status') == 'BEHIND']
        print(f"SCOREBOARD goal_met={board.get('goal_met')} behind={','.join(behind) or '-'}")
    except Exception as exc:
        print(f'SCOREBOARD unreadable: {exc}')


if __name__ == '__main__':
    main()
