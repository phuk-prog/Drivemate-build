# The automatic improvement loop

One watcher cycle runs about every 30 minutes (a scheduled task on the owner's machine). Each cycle is stateless:
everything it needs is in this file, in `loop_state.json`, in the scoreboard and on GitHub.

## Goal
`goal_met = true` on the scoreboard: all five metrics are BEAT or MATCH for DriveMate against the best of OSRM,
Valhalla and GraphHopper (see SCOREBOARD.md): routes found, road agreement, travel-time accuracy (against the
proxy reference model), wrong-turn recovery, guidance detail. Then stop and tell the owner.

## Places
- Lab repo (public, free CI minutes): https://github.com/phuk-prog/Drivemate-build, local clone `C:\Users\PH_UK\Drivemate-build`.
  It holds the lab and a COPY of the app code under `app/` that the lab builds.
- App repo (private, the real product): phuk-prog/Drivemate-apk, local clone `C:\Users\PH_UK\DriveMate`.
- PowerShell needs `$env:Path = [System.Environment]::GetEnvironmentVariable("Path","Machine") + ";" + [System.Environment]::GetEnvironmentVariable("Path","User")` before `gh` works.
- Commit messages end with `Co-Authored-By: Claude Sonnet 5.5 <noreply@anthropic.com>`; git identity is already set in both clones.

## One cycle
1. `git pull` the lab clone. Read `loop_state.json`. If `"enabled": false`, say so and stop (kill switch).
2. Run `python lab/navigation/collect.py results-collected` from the lab clone. It downloads the newest successful
   artifacts of every lab workflow and prints the scoreboard. Read the last line `SCOREBOARD goal_met=... behind=...`.
3. **Baseline incomplete?** If any metric is NO-DATA, or a lab workflow has no successful run: check
   `gh run list -R phuk-prog/Drivemate-build --limit 15`; if a needed workflow is not running, start it
   (`gh workflow run <file> -R phuk-prog/Drivemate-build`; files: nav-lab.yml, nav-drivemate.yml, nav-emulator.yml,
   nav-reroute.yml, nav-eta-reference.yml); if one failed, read `gh run view ID --log-failed`, fix the LAB cause in the
   lab clone (commit to main: lab files only) and re-run. Do NOT start improvers yet. Record what you did and stop.
4. **Goal met?** Write the final report to `reports/loop-final.md`, set `"enabled": false`, tell the owner, stop.
5. **Improver in flight?** If `improvers_in_flight` has entries, check their PRs/CI (`gh pr view`, `gh run list`).
   Merged or closed ones leave the list. If one is still open and under 3 hours old, do nothing more this cycle.
   Never have more than TWO improvers in flight, and never two in the same code area (the owner approved two at once on 2026-12-11).
6. **Otherwise start one improver**, for the BEHIND metric with the largest relative gap, ignoring every metric
   listed in `skip_metrics` in `loop_state.json` (and `goal_met` does not need them while they are skipped). The travel-time metric is skipped until
   its reference model is validated: with the v1 model the engine closest to the reference is simply the slowest
   one, so "winning" would mean making DriveMate's ETAs worse. Never start an improver that would only change an
   ETA constant, (ties: reliability first,
   then recovery, ETA, guidance, road agreement). Stop instead if `iteration >= max_iterations`; then write
   `reports/loop-stopped.md` explaining where it stands and ask the owner.
   Use the Agent tool (subagent_type general-purpose) with the brief template below. Increment `iteration`, add the
   improver to `improvers_in_flight`, append a line to `history`, commit `loop_state.json` to lab main.
7. When an improver reports back: re-run the lab on its branch, compare scoreboards (see "Evaluating a change"),
   write the verdict into the app PR description, and apply the merge rules below.

## Hold-out pairs
Pack pairs whose id ends in a number >= 40 (for example `pack-medium-45`) are HOLD-OUT. Improvers see failures and
data for the other pairs only. A change counts as an improvement only if the hold-out pairs improve too. If
`scoreboard.py` has no `--holdout` option yet, the first thing the watcher does (before any improver) is add it,
with a unit test, as a lab-only commit.

## Evaluating a change
Copy the changed files into a branch of the lab clone (same relative paths under `app/`), push the branch, and run
the lab workflows on it (`gh workflow run FILE --ref BRANCH`): nav-drivemate, nav-emulator, nav-reroute (the external
engines do not change). Score with `collect.py`-style download of that branch's runs. Better = the targeted metric
improves, no other metric gets worse than the noise band, the hold-out pairs agree, and every existing unit test of
the app repo passes (`./gradlew --offline :app:testDebugUnitTest` in the app clone).

## Rules the loop must never break
- **No gaming.** Do not tune a constant just to hit a proxy target (the ETA reference is a proxy, not truth: a fix
  must be justified by something real such as a documented speed limit or a measured defect), do not special-case
  pair ids or coordinates, do not delete or loosen a check, a gate, a test or a policy script.
- **Safety-relevant changes need the owner.** Anything touching guidance wording or timing, road matching,
  rerouting decisions, speed limits and warnings, lane guidance, or arrival: open the PR in the app repo, run CI,
  write the evidence, then WAIT. Never merge it. The loop merges nothing in the app repo by itself.
- Lab-only changes (files under `lab/`, workflows, docs) may be merged by the watcher.
- Never sign, release, tag or publish an APK. Never touch signing secrets or the release workflows.
- No code copied from copyleft sources (OsmAnd is GPLv3). Ideas only, own implementation. MIT/BSD/Apache code only
  with its licence notice, recorded in LEGAL.md.
- No personal or drive data. No commercial routing APIs. Respect LEGAL.md.
- One branch and one PR per change, in the app repo (`fix/nav-<short-name>`), with a regression test.
- Budget: `max_iterations` improver rounds (see state file). If two consecutive improvers make no progress on the same
  metric, stop and ask the owner what to try.

## Improver brief (give this to the improver agent, filled in)
"You are an improver for the DriveMate offline navigation engine. Target metric: <metric>, DriveMate <value> vs best
other <value> (<engine>). The evidence is in <path to the dev-pair failures/rows>. Find the root cause in the app code
at C:\Users\PH_UK\DriveMate (private repo, branch from main, name fix/nav-<short>), with a regression test that fails
before and passes after. You may use the failing DEV pairs; you may not look at the hold-out pairs. Rules: <paste the
rules above>. Run the app's unit tests offline. Open a PR (body: root cause, change, tests, risk, how it was measured)
and report PR URL, root cause in two sentences, risk, and what you could not verify."

