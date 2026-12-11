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
| 5 | the whole pack: **baseline, not a step** | 1,000 | 0.3-9 km |

A rung is passed at 100 %: every pair passes every check. Then run the next rung.

Rung 5 is the routing baseline for the Navigation Excellence standard (owner, 11 Dec 2026; RTE-01 asks for at
least 1,000 distinct scenarios). Same checks, plus the routing-time distribution (min, P50, P90, P95, P99, max,
mean, sd; slow and failed routes kept) and the first route after the pack is opened. The time is measured on the CI
machine's JVM, so it is diagnostic: approval needs the reference phone. Pairs alternate `development` and
`validation`; validation pairs are held back and must never be used to tune the engine.

## Checks (per pair)
| Check | Passes when |
|---|---|
| Found | a route comes back |
| Ends | it starts and ends within 25 m of the requested points |
| Legal | no wrong-way, no-entry (incl. part-time bans), banned turn (matching also prefers a road that allows the driving direction within 1 m of a one-way that does not; added after rung 4 showed the same wrong-way flags for all four engines at the same points), incl. restrictions that run through a connecting road (via way; added after rung 3 showed GraphHopper and Valhalla breaking one that DriveMate follows) (matching prefers a drivable road over a closed way within 1 m of it, added after rung 3 showed a customers-only driveway and a short path beside the real road being matched; a no_u_turn counts only where the route really turns back, >= 135 degrees; added after rung 3 showed one road split in two ways tagged that way), blocking barrier (incl. rising bollards) or bus street (diagnose.py) |
| Roads | at least 90 % of it lies within 12 m of the expected route (both ways averaged); on failure the report gives the longest stretch off it and where it starts. A route identical to another engine's legal, clean route is an accepted alternative up to +10 % length, and so is a different route that the neutral free-flow model (`eta_reference.py`, same for every engine) times within +5 % of the agreed one (both listed in the report). Added after rung 1-2 showed DriveMate's differing routes were as fast or faster by that model |
| Length | within 5 % (or 30 m) of the expected route |
| Time | REPORTED, NOT SCORED (since 11 Dec 2026, `TIME_COUNTS=False`): within 20 % (or 30 s) of the median travel time of the other engines that drove the same roads. The engines' own times differ by up to 2x and there is no validated reference (no recorded real drives), so a time gap says nothing about who is right. Turn it on in `ladder.py` once real drives exist |
| No service shortcut | no more than 30 m of service road (car park / access road) away from the ends, unless the expected route uses one |
| No U-turn | no more U-turns (same road driven back) than the expected route |
| Speed | routed in 1 s or less (warm) |

Results: the job summary and the `nav-ladder-rungN` artifact (`ladder.md`, `ladder.json`, every engine's rows).
Last line of the score step: `LADDER rung=N drivemate=PCT passed=... next=N`.

## Fixing what it finds
Each failure names the pair, the check and the numbers (for example "different roads: 61 % on the expected
route; longest stretch off it 240 m from [lat, lon]"). Fix the root cause in the app repo (Drivemate-apk) with a
regression test, copy the change into `app/` here on a branch, and run the ladder on that branch
(`--ref BRANCH`). Do not tune limits or special-case pairs to pass. Safety-relevant changes (guidance, matching,
rerouting, speed limits, arrival) wait for the owner. Map data (c) OpenStreetMap contributors (see LEGAL.md).
