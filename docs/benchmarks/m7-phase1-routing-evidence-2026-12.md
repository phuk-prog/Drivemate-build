# M7 offline route/map-data correctness — Phase 1 diagnostic decision (2026-12-11)

Scope: public Drivemate-build only. This is evidence within M7, not a competing milestone list. Phase 0 exact baseline: 49/50, rung4-28 remains unexplained; 48% road agreement and 5101 m vs 3919 m. A route disagreement is not independent proof of an illegal or inferior route.

Five relevant routing implementation approaches (documentation reviewed 2026-12-11, no claims of measured end-user performance):
| Approach | Capability and limitation | Choice |
|---|---|---|
| [OSRM MLD](https://github.com/Project-OSRM/osrm-backend/wiki/Running-OSRM) | Partition/customize graph, suits reweighting; requires preprocessing and server/host resources | Retain pinned comparator, not runtime dependency |
| [OSRM CH](https://github.com/Project-OSRM/osrm-backend/wiki/Running-OSRM) | Precomputed shortcuts, query speed; profile changes require preprocessing | Alternative for future controlled trial, not adopted |
| [Valhalla dynamic costing](https://github.com/valhalla/valhalla/blob/master/docs/docs/concepts/costing/dynamic-costing.md) | Runtime edge/turn costs and tiles; hierarchy choices can affect route optimality | Retain pinned comparator, do not copy implementation |
| [GraphHopper landmark hybrid](https://github.com/graphhopper/graphhopper/blob/master/docs/core/routing.md) | Landmark preprocessing and flexible queries | Retain comparator; test same map and profile |
| [GraphHopper flexible Dijkstra/A*](https://github.com/graphhopper/graphhopper/blob/master/docs/core/routing.md) | Minimal preprocessing; slower on large graphs, good oracle approach with independently specified weights | Prefer independent exhaustive small-graph truth before tuning DriveMate; no vendor engine is ground truth |

Decision: retain original DriveMate engine; expand the deterministic same-map diagnostics from 50 to 1000 unique pairs, and independently validate each engine's evidence denominator, latency, route and diagnosis presence. Do not change route weights to fit comparator consensus. Required workflows run for all PRs, not only lab changes. No live location collection, external service, vendor lock-in, production app modification or licence change; OSM attribution preserved. CI runtime increases; bounded workflow timeout, lab-only rollback. Offline correctness, reliability and legal restrictions outweigh polish; driver cognitive load, accessibility and presentation are unchanged and need emulator UI checks in their own M7 scope. Current comparator CLI timings are host-only and not device performance.

Measurable checks: 50 unchanged locked pairs; 1000 deterministic unique expanded pairs; all four engine reports have exactly one row per attempt and all successful routes diagnosed; failed attempts remain denominator. Negative regressions for missing diagnosis, engine, timing, duplicate rows and no route. Reject incomplete evidence; never label comparator agreement as independent road truth or advance rung 4 while failing. Exact-head protected checks and both AOSP profiles; no real-road/public release approval.

Failure-learning: rung4-28 retained unchanged from Phase 0; additionally legacy ladder tests could pass without a diagnosis file. Strict evidence audit prevents treating incomplete diagnostics as complete, with regression fixtures. Phase 1 cannot be accepted as product Excellent until independent directed-legality truth, route-choice root cause, and applicable raw emulator metric evidence exist.
