"""Position-tracking metrics for drive0, identical for every engine.

Input: the drive from sim.make_drive and one answer per DELIVERED fix (None = the engine gave no position for that
fix, else {'lat', 'lon'} and optionally 'confident'/'held' for DriveMate). The reference is the true position of the
virtual car in the same second. Only derived numbers are produced."""
import math
import statistics as st

from sim import SPEED, Path, to_xy

RIGHT_M = 15.0        # error below this counts as "right again"
RIGHT_RUN = 3         # ... for this many answered fixes in a row
OFF_PLANNED_M = 30.0  # matched path further than this from the engine's own route ...
OFF_PLANNED_FIXES = 3  # ... for this many fixes in a row is an off-route event
TELEPORT_BACK_M = 30.0
TELEPORT_FWD_EXTRA_M = 60.0


def pct(values, p):
    v = sorted(values)
    return v[min(len(v) - 1, int(round(p / 100 * (len(v) - 1))))] if v else None


def _runs(flags, min_len):
    count, run = 0, 0
    for f in flags + [False]:
        if f:
            run += 1
        else:
            if run >= min_len:
                count += 1
            run = 0
    return count


def score(path_geometry, drive, answers):
    """answers: dict fix index -> None or {'lat', 'lon', ...} for every delivered fix of the drive."""
    path = Path(path_geometry)
    delivered = [f for f in drive['fixes'] if f['delivered']]
    rows = []
    for f in delivered:
        a = answers.get(f['i'])
        row = {'i': f['i'], 'answered': a is not None}
        if a is not None:
            ax, ay = to_xy(a['lat'], a['lon'])
            tx, ty = to_xy(f['truth_lat'], f['truth_lon'])
            row['err'] = math.hypot(ax - tx, ay - ty)
            row['along'], row['off_planned'] = path.project(ax, ay)
        rows.append(row)
    ans = [r for r in rows if r['answered']]
    errs = [r['err'] for r in ans]
    ev = drive.get('event')
    out = {'fixes_delivered': len(rows), 'answered': len(ans),
           'answered_share': round(len(ans) / len(rows), 4) if rows else None,
           'err_p50_m': _r(pct(errs, 50)), 'err_p95_m': _r(pct(errs, 95)), 'err_max_m': _r(max(errs) if errs else None),
           'err_mean_m': _r(st.mean(errs) if errs else None)}
    if any(a and 'confident' in a for a in answers.values()):  # DriveMate: how many fixes were a confident match
        out['confident_share'] = round(sum(1 for a in answers.values() if a and a.get('confident')) / len(rows), 4)
        out['held_fixes'] = sum(1 for a in answers.values() if a and a.get('held'))
    # leaving its own planned route: the matched position is further than 30 m from the engine's route for 3+ fixes
    out['off_planned_events'] = _runs([r['answered'] and r['off_planned'] > OFF_PLANNED_M for r in rows], OFF_PLANNED_FIXES)
    out['off_planned_max_m'] = _r(max((r['off_planned'] for r in ans), default=None))
    out['err_over_15m_fixes'] = sum(1 for e in errs if e > RIGHT_M)
    # along-route movement of consecutive answers: backwards steps and forward teleports
    back = fwd = 0
    for a, b in zip(ans, ans[1:]):
        dt = b['i'] - a['i']
        step = b['along'] - a['along']
        if step < -TELEPORT_BACK_M:
            back += 1
        elif step > SPEED * dt + TELEPORT_FWD_EXTRA_M:
            fwd += 1
    out['backward_jumps'], out['forward_teleports'] = back, fwd
    if ev:
        ev_rows = [r for r in rows if ev['first'] <= r['i'] <= ev['last']]
        out['event'] = {'kind': ev['kind'], 'first_fix': ev['first'], 'last_fix': ev['last']}
        if ev['kind'] in ('jump', 'stale'):
            out['event']['fixes_in_event'] = len(ev_rows)
            out['event']['answered_in_event'] = sum(1 for r in ev_rows if r['answered'])
            out['event']['wrong_in_event'] = sum(1 for r in ev_rows if r['answered'] and r['err'] > RIGHT_M)
        after = [r for r in rows if r['i'] > ev['last']]
        rec = None
        for k, r in enumerate(after):
            window = after[k:k + RIGHT_RUN]
            if len(window) == RIGHT_RUN and all(w['answered'] and w['err'] < RIGHT_M for w in window):
                rec = r
                break
        if rec is not None:
            secs = rec['i'] - (ev['last'] + 1)
            out['event']['recovered'] = True
            out['event']['recovery_s'] = secs
            out['event']['recovery_m'] = round(secs * SPEED, 1)
        else:
            out['event']['recovered'] = False
        out['event']['first_answer_after_s'] = next((r['i'] - (ev['last'] + 1) for r in after if r['answered']), None)
    return out


def _r(v, n=1):
    return None if v is None else round(v, n)


def score_one(drive, fix, answers):
    """Position error in metres of one answered fix (for the per-fix track in the artifact)."""
    a = answers[fix['i']]
    ax, ay = to_xy(a['lat'], a['lon'])
    tx, ty = to_xy(fix['truth_lat'], fix['truth_lon'])
    return math.hypot(ax - tx, ay - ty)
