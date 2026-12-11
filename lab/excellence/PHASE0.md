# Phase 0 — Excellence foundation (draft)
This branch adds benchmark tooling only; production source and release settings unchanged.
Drivemate-build is the owner-designated home of the Excellence benchmark programme; preserve APK and build routing variants as separate candidates. Preserve both commits in phase0-baseline.json; do not overwrite or merge routing until identical controlled benchmarks are available.
Targets are proposed, not competitor measurements or approved release criteria. The target register covers the existing 41 features; scope-review entries are not silently considered passed. Define fixture, timing boundaries, denominators, confidence intervals, device and network per metric before approval. The gate is an initial whole-report validator, not yet integrated into CI or existing collectors. It rejects incomplete reports and cannot approve proposed targets. Rate sample floors are screening minima; rare failure claims need independent representative samples and confidence bounds.
Run: python3 -m unittest discover -s lab/excellence -p test_excellence_gate.py
Run gate: python3 lab/excellence/excellence_gate.py lab/excellence/targets.json REPORT.json
Next: review source variants; capture exact engine image digests, dataset hashes and run commits; add adapters for existing reports, independent reference datasets and physical-device profile; run baseline; wire gate into CI after evidence validation. Do not restart disabled improvement loop or relax existing gates.


## Independent verification incident — 2026-12-11
Reviewed exact PR head `1192deb97ce45efffaa4ae60a85d6b1eabb3d62f`. [CI run 48871410757](https://github.com/phuk-prog/Drivemate-build/actions/runs/48871410757) passed the validator tests and registry check, not the product baseline. Main was `fa9352ded9ceb62c14debdbbbb2e86f4f11b4889`; GitHub reported main unprotected. Keep PR draft; do not merge or publish production changes.

Independent Python 3.12.10 execution of the fetched gate reproduced two false acceptances with a synthetic approved target profile (not actual navigation evidence):

1. One applicable rate metric, target 0.9999, samples 30000, reported value 1, zero failures/timeouts, syntactically valid commit and dataset hash, arbitrary engine version "unpinned", no raw evidence or provenance verification: gate returns integrity valid, quality excellent.
2. Append an applicable feature with an empty metrics list to the same target: gate still returns integrity valid, quality excellent.

Both are unresolved failure-learning incidents. Regression acceptance: unpinned/unbound reports and applicable empty feature sets must not earn Excellent. Reject false claims rather than bless the results. A fresh controlled baseline, independently verified provenance, approved metric definitions and AOSP API 29/35 profiles remain necessary. Physical/real-road observations are separate external release evidence, not engineering acceptance obligations. No release approval is implied.

## Evidence hardening and fresh diagnostic
- Exact historical run heads and source blob identities verified in phase0-baseline.json. The build and APK routing engines differ; no merge or performance preference is authorised.
- Run verifier with separately reviewed binding inventory: `python3 lab/excellence/excellence_gate.py lab/excellence/targets.json REPORT.json --raw RAW.json --trusted-binding BINDING.json`. The binding is a trust input, not self-authenticating: reviewer must verify exact commit, dataset, engine binary/image, raw artifact and run identity independently. Never derive a trusted binding from the report itself. Raw metric observations use unique case IDs, status (ok/failure/timeout), value (numeric or null on failure); rate/count observations binary; p50/p95 nearest rank; counts sum; rates divide by all attempts. No population reliability claim from these screening statistics. A proposed registry can never yield Excellent.
- Isolated excellence-baseline workflow captures exact commit, map clip and pair hashes, resolved container digest references, GraphHopper jar/config hashes and raw per-engine observations. First resolution is discovery, not an approved pinned lock or a product pass. Rung 4 diagnostic runs automatically on this workflow change. Do not treat successful workflow execution as passing all route cases. Existing workflows, app, release and production remain unchanged.
- Separate AOSP API 29 and API 35 profiles are mandatory for internal Android acceptance, with host/AVD/harness/network configuration recorded; no claim about physical device performance or real-road guidance. The historical physical reference and real GPS/ETA remain external evidence, not a hardware obligation for prototype acceptance.
