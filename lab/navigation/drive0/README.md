# drive0: one short simulated drive, four engines

A virtual car drives each engine's OWN planned route (constant 13.4 m/s, one GPS fix per second) under seven GPS
conditions (clean, noise, heavy noise plus outliers, 10 s dropout, 30 s dropout across a turn, 80 m jump, frozen
fix). Every condition is defined by distance along the route, with fixed seeds, so all engines suffer the same event
at the same relative place. We compare routing speed, route choice and how each engine's position tracking copes.
Map data: (c) OpenStreetMap contributors (ODbL). Only derived metrics are committed (see ../LEGAL.md).

| File | What |
|---|---|
| `scenario.json` | the chosen pair (`select_pair.py`: pack set, all four engines routed it, crow 600-1200 m, routes 900-1800 m, >= 4 geometric turns, smallest id) |
| `sim.py` | virtual car, the seven conditions, polyline encoder |
| `metrics.py` | tracking metrics, identical for every engine |
| `run_external.py` | OSRM / Valhalla / GraphHopper: 50 timed plans, HTTP overhead, map matching of every condition |
| `NavLabDrive0Test.java` (app/src/test) | DriveMate: 50 timed plans in a JVM test over the real pack, and the replay of the fixes through NavigationMatch + ReroutePolicy + WeakFixHold (as GoldenDriveReplayTest does) |
| `run_drivemate.py` | makes DriveMate's fixes from its route and scores the replay |
| `analyze_drive0.py` | writes `../reports/<date>-drive0.md` |
| `../../.github/workflows/nav-drive0.yml` | runs it all (matrix of three engines, one DriveMate job, one report job) |

Tests (plain python): `cd lab/navigation/drive0 && python -B -m unittest`.
Run: `gh workflow run nav-drive0.yml -R phuk-prog/Drivemate-build`, then download the `drive0-report` artifact.

Not comparable: DriveMate is timed in process (no HTTP, no JSON), the others over localhost HTTP; DriveMate's tracker is
an online route follower that also gets speed and bearing, the external matchers are whole-trace offline matchers.
See the caveats section of the report.
