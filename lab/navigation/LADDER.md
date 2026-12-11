# Navigation ladder

Small, exact route checks that only grow when DriveMate gets everything right.

    gh workflow run nav-ladder.yml -R phuk-prog/Drivemate-build -f rung=1

## How it works
- **Same data for every engine.** The workflow builds DriveMate's Stockport pack as the app does, then clips the
  same pinned UK OpenStreetMap snapshot (`uk-map-20261125T034434Z`, checked by SHA-256) to the pack area for OSRM,
  Valhalla and GraphHopper. A difference is then down to the engine, not the map.
- **Pairs.** Start and end points are interior points of ordinary roads (not junctions, motorways or slip roads),
  so there is exactly one road to snap to. Fixed seed: the same rung always gives the same pairs.
- **Expected route.** For each pair, the route the reference engines agree on (at least two within 90 % of each
  other). Every engine, DriveMate included, is checked against the engines *other than itself*, so all four are
  rated by the same rules. If the others disagree, any one of their routes is accepted (marked "no agreed route").

## Rungs (all inside the pack, centred on Stockport town centre)
| Rung | Area | Pairs | Straight-line length |
|---|---|---|---|
| 1 | about 1 x 1 km | 10 | 300-1000 m |
| 2 | about 2 x 2 km | 20 | 0.5-2 km |
| 3 | about 4 x 4 km | 30 | 1-4 km |
| 4 | the whole pack | 50 | 2-7 km |

A rung is passed at 100 %: every pair passes every check. Then run the next rung.

## Checks (per pair)
| Check | Passes when |
|---|---|
| Found | a route comes back |
| Ends | it starts and ends within 25 m of the requested points |
| Roads | at least 90 % of it lies within 12 m of the expected route (both ways averaged); on failure the report gives the longest stretch off it and where it starts |
| Length | within 5 % (or 30 m) of the expected route |
| Time | within 20 % (or 30 s) of the median travel time of the other engines |
| No U-turn | no more U-turns / there-and-back spurs than the expected route |
| Speed | routed in 1 s or less (warm) |

Results: the job summary and the `nav-ladder-rungN` artifact (`ladder.md`, `ladder.json`, every engine's rows).
Last line of the score step: `LADDER rung=N drivemate=PCT passed=... next=N`.

## Fixing what it finds
Each failure names the pair, the check and the numbers (for example "different roads: 61 % on the expected
route; longest stretch off it 240 m from [lat, lon]"). Fix the root cause in the app repo (Drivemate-apk) with a
regression test, copy the change into `app/` here on a branch, and run the ladder on that branch
(`--ref BRANCH`). Do not tune limits or special-case pairs to pass. Safety-relevant changes (guidance, matching,
rerouting, speed limits, arrival) wait for the owner. Map data (c) OpenStreetMap contributors (see LEGAL.md).
