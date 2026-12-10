# Navigation engine comparison: baseline

Map data: OpenStreetMap, (c) OpenStreetMap contributors, Greater Manchester extract (Geofabrik), identical for every engine. Pairs: 300 (150 Stockport, 150 Greater Manchester; short, medium, long). Derived metrics only. See LEGAL.md.

Routes every engine could answer: 299 of 300.

## Reliability and speed

| Engine | Version | Routed | Failed | Query ms p50 | p95 |
|---|---|---:|---:|---:|---:|
| graphhopper | 11.1 | 300 | 0 | 6.2 | 10.3 |
| osrm | Ok | 300 | 0 | 2.3 | 4.3 |
| valhalla | 3.9.3 | 299 | 1 | 15.6 | 37.4 |

valhalla errors: HTTP Error 400: Bad Request x1

## Journey (routes all engines answered)

| Engine | Median km | Median min | Mean speed km/h | Duration vs consensus | Distance vs consensus |
|---|---:|---:|---:|---:|---:|
| graphhopper | 7.1 | 9.6 | 43.2 | 0.904 | 0.951 |
| osrm | 7.4 | 11.5 | 36.2 | 1.231 | 1.002 |
| valhalla | 8.0 | 9.4 | 47.5 | 0.876 | 1.044 |

Ratios above 1 mean slower or longer than the other engines on the same trip.

## Turns and instructions per 10 km

| Engine | Steps | Lefts | Rights | Straight | U-turns | Roundabouts | Ramps |
|---|---:|---:|---:|---:|---:|---:|---:|
| graphhopper | 13.5 | 4.3 | 4.2 | 3.4 | 0.0 | 1.6 | 0.0 |
| osrm | 13.6 | 3.8 | 3.9 | 2.2 | 0.0 | 1.4 | 0.9 |
| valhalla | 10.6 | 3.1 | 2.7 | 2.3 | 0.0 | 1.6 | 0.8 |

## Instruction detail (share of steps)

| Engine | Has street name | Has instruction text | Steps with lane data | Roundabouts with exit number |
|---|---:|---:|---:|---:|
| graphhopper | 90% | 100% | 0.0% | 100% |
| osrm | 94% | 0% | 8.2% | 99% |
| valhalla | 89% | 100% | 0.0% | 100% |

## How closely engines follow the same roads

Share of each route within about 45 m of the other engine's route (both directions averaged).

| Pair | Median | Routes below 90% |
|---|---:|---:|
| graphhopper vs osrm | 97.3% | 128 |
| graphhopper vs valhalla | 75.0% | 188 |
| osrm vs valhalla | 96.8% | 127 |

## Where the engines disagree most (candidates for review)

| Pair id | Crow m | Slowest engine | Fastest engine | Spread | Lowest road overlap |
|---|---:|---|---|---:|---:|
| gm-short-19 | 689 | osrm | graphhopper | x1.62 | 80% |
| stockport-short-05 | 656 | osrm | graphhopper | x1.54 | 37% |
| stockport-short-08 | 1639 | osrm | graphhopper | x1.53 | 70% |
| stockport-short-24 | 1710 | osrm | valhalla | x1.53 | 100% |
| gm-medium-36 | 6973 | graphhopper | valhalla | x1.47 | 6% |
| gm-long-36 | 17704 | graphhopper | valhalla | x1.47 | 19% |
| gm-short-10 | 771 | osrm | graphhopper | x1.46 | 99% |
| gm-short-28 | 585 | osrm | graphhopper | x1.45 | 100% |
| gm-medium-00 | 4174 | valhalla | graphhopper | x1.43 | 20% |
| stockport-short-16 | 791 | valhalla | graphhopper | x1.42 | 93% |
| gm-short-01 | 1133 | valhalla | graphhopper | x1.41 | 20% |
| gm-short-26 | 1470 | osrm | graphhopper | x1.41 | 92% |

## Median minutes by trip length

| Engine | long | medium | short |
|---|---:|---:|---:|
| graphhopper | 16.3 | 9.6 | 3.2 |
| osrm | 18.5 | 11.5 | 4.0 |
| valhalla | 14.7 | 9.5 | 3.2 |
