"""Fail-closed corpus evidence audit; comparative diagnostics are not legal truth."""
import argparse
import json
import math
from pathlib import Path

ENGINES=("drivemate","osrm","valhalla","graphhopper")

def finite(value):
    return type(value) in (int,float) and math.isfinite(value) and value>=0

def audit(directory, expected):
    directory=Path(directory)
    errors=[]
    def read(name):
        try: return json.loads((directory/name).read_text(encoding="utf-8"))
        except (OSError,ValueError): errors.append("missing or invalid "+name); return None
    pairs=read("pairs.json")
    diag=read("diagnose.json")
    if not isinstance(pairs,list) or not all(isinstance(p,dict) and isinstance(p.get("id"),str) for p in pairs):
        return {"valid":False,"errors":errors+["invalid pairs"],"counts":{}}
    ids={p["id"] for p in pairs}
    if len(pairs)!=expected or len(ids)!=expected:
        errors.append("wrong or duplicate corpus denominator")
    coords={(tuple(p.get("o",[])),tuple(p.get("d",[]))) for p in pairs}
    if len(coords)!=expected: errors.append("duplicate origin/destination cases")
    if not isinstance(diag,dict): diag={}
    rules,quality=diag.get("rules",{}),diag.get("quality",{})
    counts={}
    for engine in ENGINES:
        report=read(engine+".json")
        if not isinstance(report,dict) or report.get("engine")!=engine or not isinstance(report.get("rows"),list):
            errors.append("missing engine rows "+engine);continue
        rows=report["rows"]
        if not all(isinstance(r,dict) and isinstance(r.get("id"),str) for r in rows):
            errors.append("malformed row "+engine);continue
        if {r["id"] for r in rows}!=ids or len(rows)!=expected:
            errors.append("missing duplicate or extra result "+engine)
        if not isinstance(rules.get(engine),dict) or not isinstance(quality.get(engine),dict):
            errors.append("missing diagnosis "+engine);continue
        found=0;violations=0
        for r in rows:
            k=r["id"]
            if not finite(r.get("ms")): errors.append("missing or invalid latency "+engine+"/"+k)
            if r.get("ok") is not True: continue
            found+=1
            if not finite(r.get("distance_m")) or not finite(r.get("duration_s")) or len(r.get("geometry") or [])<2:
                errors.append("malformed routed result "+engine+"/"+k)
            info=quality[engine].get(k)
            if not isinstance(info,dict) or not finite(info.get("uturns")) or not finite(info.get("service_m")):
                errors.append("missing quality diagnosis "+engine+"/"+k)
            if rules[engine].get(k): violations+=1
        counts[engine]={"attempted":len(rows),"routed":found,"reported_violations":violations}
    return {"valid":not errors,"errors":errors,"counts":counts,"note":"Completeness only; map-derived checks and agreement are not independent road truth."}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("directory");p.add_argument("--expected",type=int,required=True)
    a=p.parse_args()
    result=audit(a.directory,a.expected)
    print(json.dumps(result,indent=2))
    return 0 if result["valid"] else 1

if __name__=="__main__": raise SystemExit(main())
