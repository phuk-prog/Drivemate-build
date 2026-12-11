#!/usr/bin/env python3
"""Phase 0 evidence gate. No approval from missing or incomparable data."""
import argparse
import json
import math
import re
from pathlib import Path

SHA = re.compile(r"^[0-9a-f]{40}$")
DIGEST = re.compile(r"^[0-9a-f]{64}$")
OPS = {"lte": lambda a,b:a<=b, "lt":lambda a,b:a<b, "gte":lambda a,b:a>=b, "eq":lambda a,b:a==b}

def expected_metrics(targets):
    return [m for f in targets.get("features",[]) for m in f.get("metrics",[])] + targets.get("cross_cutting",[])

def validate(targets, report):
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
    return {"integrity":"invalid" if errors else "valid","quality":"unverified" if errors or targets.get("status")!="approved" else ("below_excellent" if below else "excellent"),"errors":errors,"below":below}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("targets",type=Path); p.add_argument("report",type=Path)
    a=p.parse_args()
    result=validate(json.loads(a.targets.read_text()),json.loads(a.report.read_text()))
    print(json.dumps(result,indent=2))
    return 0 if result["quality"]=="excellent" else 1

if __name__=="__main__": raise SystemExit(main())
