# ETA reference model `free-flow-v1`

**This is a proxy, not ground truth.** It answers "how long would a typical driver take on this exact path if
nothing but the road rules slowed them down?" using only OpenStreetMap tags. It contains no traffic and no
measured drives. Because it is identical for every engine, `engine duration / reference` shows how each engine's
speed assumptions differ on the same roads; it does not say which one matches real driving.
Map data (c) OpenStreetMap contributors (ODbL). Only derived numbers are published, never geometries.

Code: `eta_reference.py` (all constants in the `MODEL` table at the top; tests in `test_eta_reference.py`).
CI: `.github/workflows/nav-eta-reference.yml`, artifact `nav-eta-reference` with
`{"model": "free-flow-v1", "rows": {engine: {pair_id: reference_seconds}}}`.

## Formula
`time = sum(piece_length / (speed * free_flow_factor)) + roundabouts + signals/stops/crossings + turns`

The route is cut into pieces of at most 20 m; each piece is matched to a way, and its speed comes from that way.

## Speed per way
1. Posted `maxspeed`, if parseable. Bare numbers are km/h (OSM convention), `30 mph` is mph, lists take the
   minimum, `UK:nsl_single` is 60 mph and `UK:nsl_dual`/`UK:motorway` 70 mph. `none`, `signals` and unknown
   values are ignored (default applies). Conditional and per-direction limits are ignored.
2. Otherwise the UK national default for the class (mph):

| Situation | mph | Why |
|---|---|---|
| motorway | 70 | national limit |
| motorway_link | 40 | slip roads are slower; conservative guess |
| trunk/primary/secondary/tertiary/unclassified, street-lit or with sidewalk tag ("built-up") | 30 | UK: a road with street lighting is 30 mph unless signed otherwise |
| same, not built-up, `oneway=yes` (treated as one carriageway of a dual carriageway) | 70 | national limit, dual carriageway |
| same, not built-up, otherwise | 60 | national limit, single carriageway |
| `*_link`, built-up / not built-up | 30 / 40 | conservative |
| residential | 30 | almost always built-up; many are really 20 mph, so this may bias fast |
| living_street | 20 | home-zone style |
| service | 15 | car parks, access roads |

3. Roundabout ways are capped at 20 mph (circulating speed).

`free_flow_factor = 0.85` multiplies every speed: with no traffic, drivers still corner, slow for junction
approaches not otherwise counted, and many sit below the limit. 0.85 is a round engineering guess; the first
thing to tune against real data.

## Fixed delays (seconds, once per event)
| Event | s | Justification |
|---|---|---|
| roundabout entry | 5 | slow, look, enter; the circulating cap covers the rest |
| traffic signal (junction) | 15 | expected wait is roughly half the red time of a 30-s red; free-flow assumes no queue |
| signalled pedestrian crossing | 5 | stops only on demand; weighted by a modest call rate |
| zebra / marked crossing | 2 | occasional yield |
| crossing with no type | 0.5 | most are dropped kerbs |
| stop sign | 6 | full stop and look |
| give way | 2.5 | slow, usually no stop |

Nodes count when within 4 m of the route; hits of the same kind within 30 m along the route count once (several
tagged nodes of one junction). Direction tags on stop/give_way are not used, so a sign facing the other way may
be counted, and a signal on a crossing arm very near the route centre line may too.

## Turn penalty
Applied where the matched way changes (a junction), from the heading change measured 25 m before and after.
Not applied inside or into roundabouts. UK traffic drives on the left, so right turns cost more.

| Turn | Heading change | s |
|---|---|---|
| slight left / slight right | 30-60 deg | 1.0 / 1.5 |
| left / right | 60-135 deg | 3.0 / 5.0 |
| U-turn | over 135 deg | 12 |

## Matching and rejection
Nearest-segment search on a 50 m grid; a piece matches a segment within 15 m and 40 degrees heading difference
(direction-independent). A lone unmatched piece between two pieces of the same way is filled in. Unmatched
pieces are driven at 30 mph. Routes with under 90% of their length matched are rejected (`ok=false`, absent from
`eta_reference.json`, counted in the summary).

## Known biases
- Built-up status is inferred from tags (lit/sidewalk/class); untagged urban primary roads may be taken as 60 mph.
- Many residential streets are 20 mph in practice but untagged: reference too fast there.
- No traffic, no speed bumps/cameras, no gradient, no junction priority beyond the tagged nodes, no one-way or
  turn restrictions (the geometry already encodes legal path).
- Delay constants are engineering judgement, unvalidated against real drives.

## First result (CI run 48663846491, set `pack`, 596 routes, 100% matched)
Median engine/reference ratio: OSRM 0.79, GraphHopper 0.62, Valhalla 0.60, DriveMate 0.57. The reference averages
28-31 km/h on these routes against 39-52 km/h for the engines, so v1 is probably too slow for free-flow urban
driving (about 28% of its time is signal/crossing delay: roughly 8 signals and 9 signalled crossings per route).
Use the ratios to compare engines with each other; tune `MODEL` before trusting the absolute level.
