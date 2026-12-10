# Navigation engine comparison: legal and availability record

Checked 10 December 2026 against the projects' own repositories and registries. Re-check before relying on it
after any engine upgrade. This is an engineering record, not legal advice.

## What may be compared

| Engine | Licence (verified from the repository) | Latest release seen | How we run it | Automated? |
|---|---|---|---|---|
| Valhalla | MIT (`COPYING`) | 3.9.3, 17 Nov 2026 | container `ghcr.io/valhalla/valhalla:3.9.3` | yes |
| OSRM | BSD-2-Clause | v26.11.0, 1 Nov 2026 | container `ghcr.io/project-osrm/osrm-backend` (the Docker Hub `osrm/osrm-backend` image was last updated in 2021, so it is not used) | yes |
| GraphHopper | Apache-2.0 | 11.1, 29 Sep 2026 | release jar `graphhopper-web-11.1.jar` | yes |
| BRouter | MIT | v1.7.10, 17 Jul 2026 | release zip `brouter-1.7.10.zip`, local HTTP server | yes |
| Organic Maps / CoMaps | Apache-2.0 (`LICENSE`, `NOTICE`) | 2026.12.02-5 | the app, replayed on an emulator by the existing navigation lab | guidance behaviour only: no routing API |
| OsmAnd | GPLv3 for code, proprietary artwork (`LICENSE`) | no recent tagged release | the app on an emulator; the standalone router tool could not be confirmed | not yet |

Four engines can be queried automatically with identical start and end points on identical map data. The fifth
slot is the F-Droid apps replayed by `navigation-comparison-lab.yml`, which tests guidance behaviour, not routes.

## Data
All engines route on the same OpenStreetMap extract (Greater Manchester, Geofabrik). OpenStreetMap data is
ODbL: keep the attribution "(c) OpenStreetMap contributors" in every published report, and do not redistribute
the extract or any derived database from this repository.

## Rules
1. Only run engines we host ourselves, from their official releases. No scraping of any public routing website
   or app, and no use of public demo servers beyond a few manual requests.
2. Commercial routing APIs (TomTom, Google, HERE, Mapbox) are **excluded** from automated runs and from
   anything committed to this repository until their current terms have been read and permit it. Google, Apple
   and Waze apps are compared only through the owner's own recordings, never by tooling.
3. Results are stored as derived metrics (times, counts, scores). Raw route geometries from other engines are
   not committed.
4. Improvements to DriveMate must be our own implementation of an idea. Never copy or translate code from
   OsmAnd (GPLv3) or any copyleft source into the proprietary app. MIT, BSD-2 and Apache-2.0 code may be reused
   only with its licence notice kept, and each such reuse is recorded here.
5. Respect each project's trademark and name only to identify it.

## Open items
- Confirm the OSRM image tag `v26.11.0` exists on ghcr.io (the tag list was truncated).
- Decide whether OsmAnd's standalone router can be run headless; until then it is not in the automated set.
- Read the TomTom terms before including any sample of its routes.
