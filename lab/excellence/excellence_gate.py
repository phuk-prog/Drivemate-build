#!/usr/bin/env python3
"""Phase 0 evidence gate. No approval from missing or incomparable data."""
import argparse
import hashlib
import json
import math
import re
from pathlib import Path

SHA = re.compile(r"^[0-9a-f]{40}$")
DIGEST = re.compile(r"^[0-9a-f]{64}$")
OPS = {"lte": lambda a,b:a<=b, "lt":lambda a,b:a<b, "gte":lambda a,b:a>=b, "eq":lambda a,b:a==b}

def expected_metrics(targets):
    return [m for f in targets.get("features",[]) for m in f.get("metrics",[])] + targets.get("cross_cutting",[])

def digest(data):
    return hashlib.sha256(data).hexdigest()

def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()

def verify_raw(targets, report, raw_bytes, binding):
    """Binding must come from a separately reviewed, trusted evidence inventory."""
    errors = []
    if not isinstance(raw_bytes, bytes) or not isinstance(binding, dict):
        return ["independently reviewed evidence binding and raw artifact required"]
    keys = ("commit", "dataset_sha256", "engine_version", "device",
            "network_profile", "profile", "run_id")
    for key in keys:
        if binding.get(key) != report.get(key):
            errors.append("binding mismatch "+key)
    if binding.get("targets_sha256") != digest(canonical(targets)):
        errors.append("target registry hash mismatch")
    if binding.get("raw_sha256") != digest(raw_bytes):
        errors.append("raw artifact hash mismatch")
    if not DIGEST.fullmatch(str(binding.get("engine_sha256", ""))):
        errors.append("engine digest missing")
    try:
        raw = json.loads(raw_bytes)
        if not isinstance(raw, dict) or raw.get("schema") != 1:
            return errors + ["invalid raw artifact schema"]
        for key in keys:
            if raw.get(key) != binding.get(key):
                errors.append("raw context mismatch "+key)
        if raw.get("engine_sha256") != binding.get("engine_sha256"):
            errors.append("raw engine digest mismatch")
        metrics = raw.get("metrics")
        if not isinstance(metrics, dict):
            return errors + ["raw metrics must be object"]
        rows = {r["id"]: r for r in report["metrics"]}
        if set(rows) != set(metrics):
            errors.append("raw metric coverage mismatch")
        for k, row in rows.items():
            samples = metrics.get(k)
            if not isinstance(samples, list) or len(samples) != row["samples"]:
                errors.append("raw sample count mismatch "+k)
                continue
            ids, values, failures, timeouts = set(), [], 0, 0
            for sample in samples:
                ident, value, state = sample["id"], sample["value"], sample["status"]
                if not isinstance(ident, str) or not ident or ident in ids:
                    raise ValueError("duplicate or invalid sample id "+k)
                ids.add(ident)
                if state not in ("ok", "failure", "timeout"):
                    raise ValueError("invalid sample status "+k)
                failures += state == "failure"
                timeouts += state == "timeout"
                if state != "ok":
                    if value is not None:
                        raise ValueError("failed observation must not carry a value "+k)
                    continue
                if type(value) not in (int, float) or not math.isfinite(value) or value < 0:
                    raise ValueError("invalid observation "+k)
                if row["statistic"] in ("rate", "count") and value not in (0, 1):
                    raise ValueError("rate/count observation must be binary "+k)
                values.append(value)
            if failures != row["failures"] or timeouts != row["timeouts"]:
                errors.append("raw failure count mismatch "+k)
            stat = row["statistic"]
            if stat == "rate":
                value = sum(values) / len(samples)
            elif stat == "count":
                value = sum(values)
            elif stat in ("p50", "p95") and values:
                value = sorted(values)[math.ceil(len(values)*int(stat[1:])/100)-1]
            else:
                errors.append("unsupported or empty statistic "+k)
                continue
            if not math.isclose(value, row["value"], rel_tol=1e-12, abs_tol=1e-12):
                errors.append("aggregate mismatch "+k)
    except (ValueError, TypeError, KeyError, ZeroDivisionError, OverflowError) as exc:
        errors.append("invalid raw observations: "+str(exc))
    return errors

def validate(targets, report, raw_bytes=None, binding=None):
    errors, below = [], []
    def require(ok, msg):
        if not ok: errors.append(msg)
    require(targets.get("schema")==1, "target schema")
    require(report.get("schema")==1, "report schema")
    require(bool(expected_metrics(targets)), "no target metrics")
    if targets.get("status")=="approved":
        require(all(f.get("scope") in ("applicable","not_applicable") for f in targets.get("features",[])), "unresolved feature scope")
    require(bool(SHA.fullmatch(str(report.get("commit","")))), "commit SHA missing/invalid")
    require(bool(DIGEST.fullmatch(str(report.get("dataset_sha256","")))), "dataset checksum missing/invalid")
    for key in ("engine_version","device","network_profile","profile","run_id"):
        require(isinstance(report.get(key),str) and bool(report[key].strip()), f"missing {key}")
    require(report.get("profile")==targets.get("profile"), "profile mismatch")
    require(report.get("execution_success") is True, "execution failed or not confirmed")
    expected = {}
    for f in targets.get("features",[]):
        if f.get("scope") not in ("applicable_pending_review","applicable"): continue
        require(isinstance(f.get("metrics"),list) and bool(f["metrics"]), "applicable feature missing metrics: "+str(f.get("id","unknown")))
        for m in f.get("metrics") or []:
            require(m["id"] not in expected, "duplicate target "+m["id"])
            expected[m["id"]]=m
    for m in targets.get("cross_cutting",[]):
        require(m["id"] not in expected, "duplicate target "+m["id"])
        expected[m["id"]]=m
    require(bool(expected), "no applicable target metrics")
    rows = report.get("metrics",[])
    require(isinstance(rows,list), "metrics must be list")
    if not isinstance(rows,list): rows=[]
    seen=set()
    for r in rows:
        if not isinstance(r,dict):
            errors.append("invalid metric row"); continue
        k=r.get("id")
        if not isinstance(k,str) or k not in expected:
            errors.append("unknown metric "+str(k)); continue
        if k in seen: errors.append("duplicate result "+k); continue
        seen.add(k); m=expected[k]
        require(r.get("unit")==m["unit"], "unit mismatch "+k)
        require(r.get("statistic")==m["statistic"], "statistic mismatch "+k)
        n=r.get("samples")
        require(type(n) is int and n>=m["min_samples"], "insufficient samples "+k)
        require(type(r.get("failures")) is int and type(n) is int and 0<=r["failures"]<=n, "missing/invalid failure count "+k)
        require(type(r.get("timeouts")) is int and type(n) is int and 0<=r["timeouts"]<=n, "missing/invalid timeout count "+k)
        v=r.get("value")
        if type(v) not in (float,int) or not math.isfinite(v) or v<0:
            errors.append("invalid value "+k); continue
        if m["unit"]=="fraction" and v>1: errors.append("fraction out of range "+k); continue
        if r.get("failures") or r.get("timeouts"): below.append(k+": execution failures/timeouts")
        if not OPS[m["op"]](v,m["target"]): below.append(k)
    errors.extend("missing metric "+k for k in sorted(set(expected)-seen))
    if not errors and targets.get("status") == "approved":
        errors.extend(verify_raw(targets, report, raw_bytes, binding))
    return {"integrity":"invalid" if errors else "valid","quality":"unverified" if errors or targets.get("status")!="approved" else ("below_excellent" if below else "excellent"),"errors":errors,"below":below}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("targets",type=Path); p.add_argument("report",type=Path)
    p.add_argument("--raw",type=Path)
    p.add_argument("--trusted-binding",type=Path)
    a=p.parse_args()
    result=validate(json.loads(a.targets.read_text()),json.loads(a.report.read_text()),
                    a.raw.read_bytes() if a.raw else None,
                    json.loads(a.trusted_binding.read_text()) if a.trusted_binding else None)
    print(json.dumps(result,indent=2))
    return 0 if result["quality"]=="excellent" else 1

if __name__=="__main__": raise SystemExit(main())
