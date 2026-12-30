#!/usr/bin/env python3
"""Heater effectiveness fit (the owner's directive, 2026-12-30).

From the house's logged record: for each stretch where the
heater held one level, how fast did the cabin temperature
move, at what indoor-outdoor difference? Output: a per-level
gross heating rate, a shared heat-loss slope, the per-step
gain, and the response lag - the numbers a brain needs to
size its steps instead of nudging on a fixed clock.

Model: cabin_rate(level, dT) = a[level] - k * dT, where
dT = cabin - outdoor (F). a[level] is the level's gross
rate at dT = 0; k is the cabin's heat-loss slope. OFF
segments (level 0) fit the pure loss line as a check.

Stdlib only. Reads the store copies in ./data/, writes
effectiveness.json beside this script.
"""
import json
import math
import os
import sys
from datetime import datetime

HERE = os.path.dirname(os.path.abspath(__file__))
DATA = os.path.join(HERE, "data")


def parse_ts(s):
    return datetime.fromisoformat(s).timestamp()


def load_series():
    cabin, outdoor = {}, {}
    with open(os.path.join(DATA, "temppro-store.jsonl")) as f:
        for line in f:
            try:
                r = json.loads(line)
                t = int(parse_ts(r["ts"]) // 60) * 60
            except Exception:
                continue
            if r.get("unit") == "tp357s-cabin":
                cabin[t] = r["temp_f"]
            elif r.get("unit") == "ibc-outdoor":
                outdoor[t] = r["temp_f"]
    level, case = {}, {}
    with open(os.path.join(DATA, "heater-state.jsonl")) as f:
        for line in f:
            try:
                r = json.loads(line)
                t = int(parse_ts(r["ts"]) // 60) * 60
            except Exception:
                continue
            running = "running" in (r.get("state") or "")
            lv = r["setpoint"] if running else 0
            level.setdefault(t, []).append(lv)
            if r.get("case_temp_f") is not None:
                case.setdefault(t, []).append(r["case_temp_f"])
    level = {t: sorted(v)[len(v) // 2] for t, v in level.items()}
    case = {t: sum(v) / len(v) for t, v in case.items()}
    return cabin, outdoor, level, case


def segments(level):
    """Maximal constant-level runs on the minute grid."""
    ts = sorted(level)
    segs, start, cur = [], ts[0], level[ts[0]]
    prev = ts[0]
    for t in ts[1:]:
        if level[t] != cur or t - prev > 180:
            segs.append((start, prev, cur))
            start, cur = t, level[t]
        prev = t
    segs.append((start, prev, cur))
    return segs


def slope(points):
    """Least-squares slope in F per hour."""
    n = len(points)
    if n < 5:
        return None
    mx = sum(p[0] for p in points) / n
    my = sum(p[1] for p in points) / n
    sxy = sum((p[0] - mx) * (p[1] - my) for p in points)
    sxx = sum((p[0] - mx) ** 2 for p in points)
    if sxx == 0:
        return None
    return sxy / sxx * 3600.0


def fit(cabin, outdoor, level, lag_min):
    """One fit at a given post-step exclusion lag.

    Segment model: cabin_slope = a[level] - k*dT
    + m*outdoor_slope. The outdoor-trend term absorbs
    weather fronts and morning solar warm-up passing
    through the (incomplete) outdoor series - without it,
    levels that happened to be held during cold snaps
    fit as weak levels.
    """
    rows = []
    for (a, b, lv) in segments(level):
        dur = (b - a) / 60.0
        if dur < 15:
            continue
        pts, dts, opts = [], [], []
        t = a + lag_min * 60
        while t <= b:
            if t in cabin:
                pts.append((t, cabin[t]))
                if t in outdoor:
                    dts.append(cabin[t] - outdoor[t])
                    opts.append((t, outdoor[t]))
            t += 60
        if len(pts) < 10 or len(dts) < 5:
            continue
        s = slope(pts)
        if s is None:
            continue
        rows.append({"level": lv, "slope": s,
                     "dT": sum(dts) / len(dts),
                     "oslope": slope(opts) or 0.0,
                     "minutes": dur, "start": a})
    by_lv = {}
    for r in rows:
        by_lv.setdefault(r["level"], []).append(r)

    def demeaned_coef(key):
        num = den = 0.0
        for lv, rs in by_lv.items():
            if len(rs) < 2:
                continue
            mk = sum(r[key] for r in rs) / len(rs)
            ms = sum(r["slope"] for r in rs) / len(rs)
            for r in rs:
                num += (r[key] - mk) * (r["slope"] - ms)
                den += (r[key] - mk) ** 2
        return num / den if den > 0 else 0.0

    k = -demeaned_coef("dT")
    m = demeaned_coef("oslope")
    a_lv, sse = {}, 0.0
    for lv, rs in by_lv.items():
        w = sum(r["minutes"] for r in rs)
        a_lv[lv] = sum((r["slope"] + k * r["dT"]
                        - m * r["oslope"]) * r["minutes"]
                       for r in rs) / w
        for r in rs:
            pred = a_lv[lv] - k * r["dT"] + m * r["oslope"]
            sse += (r["slope"] - pred) ** 2 * r["minutes"]
    return k, m, a_lv, rows, sse


def isotonic(values, weights):
    """Pool-adjacent-violators, non-decreasing."""
    v = list(values)
    w = list(weights)
    i = 0
    blocks = [[x, wt, 1] for x, wt in zip(v, w)]
    while i < len(blocks) - 1:
        if blocks[i][0] > blocks[i + 1][0]:
            tw = blocks[i][1] + blocks[i + 1][1]
            tv = (blocks[i][0] * blocks[i][1]
                  + blocks[i + 1][0] * blocks[i + 1][1]) / tw
            blocks[i] = [tv, tw, blocks[i][2] + blocks[i + 1][2]]
            del blocks[i + 1]
            if i > 0:
                i -= 1
        else:
            i += 1
    out = []
    for tv, tw, n in blocks:
        out.extend([tv] * n)
    return out


def post_step_trajectory(cabin, level):
    """Mean cabin rate in 5-min bins after upward steps."""
    ts = sorted(level)
    steps = []
    for i in range(1, len(ts)):
        if level[ts[i]] > level[ts[i - 1]] and \
                ts[i] - ts[i - 1] <= 180:
            steps.append(ts[i])
    bins = {}
    for st in steps:
        for b0 in range(0, 30, 5):
            pts = [(t, cabin[t]) for t in
                   range(st + b0 * 60, st + (b0 + 5) * 60, 60)
                   if t in cabin]
            s = slope(pts)
            if s is not None:
                bins.setdefault(b0, []).append(s)
    return {b: round(sum(v) / len(v), 2)
            for b, v in sorted(bins.items()) if len(v) >= 3}, \
        len(steps)


def main():
    cabin, outdoor, level, case = load_series()
    print("minutes: cabin %d, outdoor %d, level %d"
          % (len(cabin), len(outdoor), len(level)))
    best = None
    for lag in range(0, 16, 2):
        k, m, a_lv, rows, sse = fit(cabin, outdoor, level,
                                    lag)
        print("lag %2d min: k=%.4f m=%.3f sse=%.1f n=%d"
              % (lag, k, m, sse, len(rows)))
        if best is None or sse < best[0]:
            best = (sse, lag, k, m, a_lv, rows)
    sse, lag, k, m, a_lv, rows = best
    traj, nsteps = post_step_trajectory(cabin, level)
    by_lv = {}
    for r in rows:
        by_lv.setdefault(r["level"], []).append(r)
    # Regularized advisory table: isotonic over levels
    # 1..10 (weights = fitted minutes), missing levels
    # interpolated from the regularized neighbors and
    # marked. Level 0 stays the raw loss check.
    present = [lv for lv in range(1, 11) if lv in a_lv]
    weights = [sum(r["minutes"] for r in by_lv[lv])
               for lv in present]
    iso = isotonic([a_lv[lv] for lv in present], weights)
    reg = dict(zip(present, iso))
    table = {}
    for lv in range(1, 11):
        if lv in reg:
            table[lv] = (reg[lv], False)
        else:
            lo = max([p for p in present if p < lv],
                     default=None)
            hi = min([p for p in present if p > lv],
                     default=None)
            if lo is not None and hi is not None:
                v = reg[lo] + (reg[hi] - reg[lo]) * \
                    (lv - lo) / (hi - lo)
            elif lo is not None:
                v = reg[lo]
            else:
                v = reg[hi]
            table[lv] = (v, True)
    levels_out = {}
    for lv in sorted(a_lv):
        rs = by_lv[lv]
        levels_out[str(lv)] = {
            "a_fph": round(a_lv[lv], 3),
            "a_fph_regularized": round(table[lv][0], 3)
            if lv >= 1 else None,
            "segments": len(rs),
            "minutes": int(sum(r["minutes"] for r in rs)),
            "mean_slope_fph": round(
                sum(r["slope"] for r in rs) / len(rs), 3),
            "mean_dT": round(
                sum(r["dT"] for r in rs) / len(rs), 1),
        }
    for lv in range(1, 11):
        if str(lv) not in levels_out:
            levels_out[str(lv)] = {
                "a_fph": None,
                "a_fph_regularized": round(table[lv][0], 3),
                "interpolated": True, "segments": 0,
                "minutes": 0}
    gains = [table[lv + 1][0] - table[lv][0]
             for lv in range(1, 10)]
    out = {
        "fitted_from": "temppro-store + heater-state (NY)",
        "lag_min": lag,
        "k_loss_fph_per_df": round(k, 4),
        "outdoor_trend_coef": round(m, 3),
        "levels": levels_out,
        "step_gain_fph_median": round(
            sorted(gains)[len(gains) // 2], 3),
        "step_gains_fph_regularized":
            [round(g, 3) for g in gains],
        "post_step_rate_bins_fph": traj,
        "up_steps_seen": nsteps,
        "note": "rate(level, dT) = a_fph - k*dT (+ m*"
                "outdoor_slope in the fit). Advisory table "
                "= a_fph_regularized (isotonic over levels, "
                "missing levels interpolated and marked). "
                "Level 0 = off (raw loss check only).",
    }
    with open(os.path.join(HERE, "effectiveness.json"),
              "w") as f:
        json.dump(out, f, indent=1, sort_keys=True)
    print(json.dumps(out, indent=1, sort_keys=True))


if __name__ == "__main__":
    main()
