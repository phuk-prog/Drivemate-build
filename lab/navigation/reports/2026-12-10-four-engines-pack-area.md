# Navigation engine comparison: baseline

Map data: OpenStreetMap, (c) OpenStreetMap contributors, Greater Manchester extract (Geofabrik), identical for every engine. Pairs analysed: 51 (from the fixed pairs file; filters: --bbox=-2.245,53.365,-2.135,53.425). Derived metrics only. See LEGAL.md.

Routes every engine could answer: 50 of 51.

## Reliability and speed

| Engine | Version | Routed | Failed | Query ms p50 | p95 |
|---|---|---:|---:|---:|---:|
| drivemate | app 2.3.26 offline engine | 50 | 1 | 19.6 | 43.6 |
| graphhopper | 11.1 | 51 | 0 | 7.8 | 11.1 |
| osrm | Ok | 51 | 0 | 1.9 | 2.7 |
| valhalla | 3.9.3 | 51 | 0 | 12.1 | 20.1 |

drivemate errors: CoverageException: No connected route inside pilot limits x1

## Journey (routes all engines answered)

| Engine | Median km | Median min | Mean speed km/h | Duration vs consensus | Distance vs consensus |
|---|---:|---:|---:|---:|---:|
| drivemate | 2.6 | 3.3 | 47.2 | 0.872 | 0.998 |
| graphhopper | 2.5 | 3.8 | 40.6 | 0.983 | 0.997 |
| osrm | 2.6 | 4.8 | 33.6 | 1.271 | 1.002 |
| valhalla | 3.0 | 4.1 | 43.9 | 1.017 | 1.034 |

Ratios above 1 mean slower or longer than the other engines on the same trip.

## Turns found from the route shape (same method for every engine), per 10 km

| Engine | Lefts | Rights | U-turns |
|---|---:|---:|---:|
| drivemate | 12.0 | 11.1 | 0.21 |
| graphhopper | 12.5 | 10.9 | 0.11 |
| osrm | 10.4 | 9.5 | 0.15 |
| valhalla | 9.5 | 9.3 | 0.04 |

## Instructions per 10 km (engines that report an instruction list)

| Engine | Steps | Lefts | Rights | Straight | U-turns | Roundabouts | Ramps |
|---|---:|---:|---:|---:|---:|---:|---:|
| graphhopper | 25.6 | 9.5 | 7.5 | 6.0 | 0.1 | 2.6 | 0.0 |
| osrm | 23.6 | 7.3 | 6.6 | 3.3 | 0.1 | 2.7 | 1.0 |
| valhalla | 19.4 | 6.1 | 5.4 | 3.9 | 0.0 | 3.1 | 1.0 |

## Instruction detail (share of steps)

| Engine | Has street name | Has instruction text | Steps with lane data | Roundabouts with exit number |
|---|---:|---:|---:|---:|
| graphhopper | 95% | 100% | 0.0% | 100% |
| osrm | 96% | 0% | 4.7% | 96% |
| valhalla | 91% | 100% | 0.0% | 100% |

## How closely engines follow the same roads

Share of each route within about 45 m of the other engine's route (both directions averaged).

| Pair | Median | Routes below 90% |
|---|---:|---:|
| drivemate vs graphhopper | 100.0% | 16 |
| drivemate vs osrm | 100.0% | 9 |
| drivemate vs valhalla | 92.6% | 23 |
| graphhopper vs osrm | 100.0% | 17 |
| graphhopper vs valhalla | 75.3% | 30 |
| osrm vs valhalla | 97.5% | 20 |

## Where the engines disagree most (candidates for review)

| Pair id | Crow m | Slowest engine | Fastest engine | Spread | Lowest road overlap |
|---|---:|---|---|---:|---:|
| stockport-medium-32 | 3155 | osrm | drivemate | x3.53 | 57% |
| stockport-short-08 | 1639 | osrm | drivemate | x1.69 | 70% |
| stockport-short-42 | 663 | osrm | drivemate | x1.58 | 81% |
| stockport-short-05 | 656 | osrm | drivemate | x1.58 | 37% |
| stockport-short-31 | 591 | osrm | drivemate | x1.55 | 100% |
| stockport-short-16 | 791 | valhalla | drivemate | x1.54 | 93% |
| stockport-short-02 | 1455 | osrm | drivemate | x1.52 | 100% |
| stockport-short-23 | 1361 | osrm | drivemate | x1.48 | 8% |
| stockport-short-39 | 1702 | osrm | drivemate | x1.48 | 54% |
| stockport-short-43 | 1009 | osrm | drivemate | x1.48 | 41% |
| stockport-short-45 | 1906 | graphhopper | drivemate | x1.47 | 25% |
| stockport-short-29 | 1040 | osrm | drivemate | x1.46 | 70% |

## Median minutes by trip length

| Engine | long | medium | short |
|---|---:|---:|---:|
| drivemate | 10.8 | 7.6 | 2.5 |
| graphhopper | 12.0 | 9.4 | 2.8 |
| osrm | 15.0 | 10.8 | 3.6 |
| valhalla | 13.3 | 9.0 | 2.9 |
