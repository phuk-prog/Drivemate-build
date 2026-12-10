# Wrong-turn recovery lab

Every engine suffers exactly the same mistake; we compare how it recovers. Map data: (c) OpenStreetMap contributors
(ODbL), Greater Manchester extract. Only derived metrics are committed (see LEGAL.md).

## The fault (`faults.json`, made by `faults.py`)
About 100 faults, one per selected `pack` pair (the 150 pairs inside DriveMate's offline pack), fixed seed.
For a pair, OSRM's route is used once to choose a junction that has at least 150 m of route behind it and 250 m
ahead. The driver leaves the route there on another outgoing drivable road (never the road the route came from or
continues on, one-way rules respected, no private/no-access ways) and drives 80-150 m down it. The fault is then
fixed data:

`{id, pair, kind: "wrong_turn", position [lat, lon], heading (deg, direction of travel away from the junction),
along_m (distance along the planned route to the junction), junction [lat, lon], dest [lat, lon], wrong_m,
wrong_highway}`

`position` is a vertex of a real drivable OSM way at least 40 m from the planned route and inside the pack area, so
all engines, including DriveMate, can start there. OSRM only picks the junction; no engine gets an advantage from
the fault being on "its" route. `python3 -m unittest test_reroute` checks the generator on a synthetic grid.

## The query
Each engine routes `position -> dest`, with the heading where supported: OSRM `bearings=h,60;`, Valhalla
`locations[0].heading` (tolerance 60), GraphHopper `heading=h` (flexible mode, `ch.disable=true`; soft 300 s penalty
for starting against the heading), DriveMate raw engine `travelBearing`. The DriveMate app's
`NativeRegionalRouter.reroutePreview` takes no heading, so `reroute_drivemate-app.json` has `heading_used: false`
(and `with_heading_duration_s` for the same query with the heading).

## Metrics (`reroute_<engine>.json` rows)
- `ok`, `error`: did the engine find a route. `ms`: client round trip of the reroute query (GraphHopper without CH
  is slower by construction).
- `new_duration_s`, `new_distance_m`: the recovery route from the fault position.
- `base_duration_s`, `base_distance_m`: the same engine's route from the fault's **junction** to the destination
  (no heading): what the driver still had to do before the mistake.
- `detour_pct = 100 * (new_duration_s / base_duration_s - 1)`: the time the wrong turn costs, as a percentage of
  the engine's own remaining time at the junction. It includes the 80-150 m driven wrongly and the way back, so a
  good recovery is a small positive number. It is a ratio of one engine's own times, so differing speed models and
  map interpretation cancel to first order, and no engine's route is used to judge another's. Short remaining
  routes inflate it; compare medians and 90th percentiles, and look at `new_duration_s - base_duration_s` as well.
