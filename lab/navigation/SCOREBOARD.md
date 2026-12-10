# DriveMate scoreboard

`scoreboard.py` scores DriveMate against the best of OSRM, Valhalla and GraphHopper on the 150 `pack` pairs,
using five metrics. Map data: (c) OpenStreetMap contributors. Only derived numbers are produced (see LEGAL.md).

    python scoreboard.py RESULTS_DIR [--out-json scoreboard.json] [--out-md scoreboard.md]

RESULTS_DIR is searched recursively for engine files (`*.json` with `engine` and a `rows` list), optional
`eta_reference.json` and optional `reroute_<engine>.json`. DriveMate is `drivemate-app` if present, else `drivemate`.

| Metric | Measure | MATCH if |
|---|---|---|
| Reliability | share of pack pairs routed | >= best other - 1 point |
| Road agreement | median overlap with the other engines' routes, pairs all engines routed | >= best other - 2 points |
| Travel-time accuracy | median abs. % error of duration vs reference (lower is better) | <= best other + 2 points |
| Wrong-turn recovery | success share, and median detour % (lower is better) | success >= best - 1 point and detour <= best * 1.1 (at least 0.5 pt slack) |
| Guidance detail | mean of street-name share, roundabout exit-number share, text share, lane coverage | >= best other - 2 points |

Statuses: BEAT = strictly better than the best other engine; MATCH = equal or inside the noise band;
BEHIND = outside the noise band (listed with numbers in the report); NO-DATA = a needed engine or file is
missing. `goal_met` is true only when all five are BEAT or MATCH. Gap is positive when DriveMate is ahead.

The travel-time reference is a proxy model, not ground truth. Raw DriveMate (`drivemate`) has no instruction
fields, so guidance is NO-DATA for it.
