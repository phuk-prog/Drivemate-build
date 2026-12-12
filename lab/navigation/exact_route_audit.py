"""Source-ID audit of original synthetic DriveMate route results; not road-release proof."""
import argparse
import json
from pathlib import Path

def audit_route(row, ways, barriers, restrictions, via_restrictions, policy):
    if row.get("ok") is not True:
        return {"status":"no_route","flags":[],"unresolved":[]}
    nodes,ids,edges=row.get("node_ids"),row.get("way_ids"),row.get("edge_ids")
    if not isinstance(nodes,list) or not isinstance(ids,list) or not isinstance(edges,list) or len(nodes)!=len(ids)+1 or len(edges)!=len(ids) or not ids:
        return {"status":"unresolved","flags":[],"unresolved":["missing source edge trace"]}
    flags=[];unknown=[]
    for i,w in enumerate(ids):
        way=ways.get(w)
        if not way:
            unknown.append({"edge":i,"way":w,"reason":"way missing from pinned source"});continue
        source=[n[0] for n in way["nodes"]]
        a=[k for k,n in enumerate(source) if n==nodes[i]]
        b=[k for k,n in enumerate(source) if n==nodes[i+1]]
        if len(a)!=1 or len(b)!=1 or a[0]==b[0]:
            unknown.append({"edge":i,"way":w,"reason":"source endpoints missing or ambiguous"});continue
        x,y=a[0],b[0];tags=way["tags"]
        entry=policy.no_entry(tags);bus=policy.bus_street(tags);one=policy.oneway_sign(tags)
        def flag(kind,why):flags.append({"edge":i,"way":w,"kind":kind,"why":why})
        if entry:flag("source_access",entry)
        if bus:flag("source_bus_street",bus)
        if one and one!=(1 if y>x else -1):flag("source_wrong_way","direction differs from source tag")
        # Endpoints of the entire route can be adjacent to an entrance; internal traversed barrier nodes are flagged.
        for n in source[min(x,y):max(x,y)+1]:
            if n in barriers and n not in (nodes[0],nodes[-1]):
                flag("source_barrier",str(n))
        if i:
            for r in restrictions:
                if r["from"]!=ids[i-1] or r["via"]!=nodes[i]:continue
                k=r["kind"]
                if k=="no_u_turn":
                    if r["to"]==w and nodes[i-1]==nodes[i+1]:flag("source_turn",k)
                elif (k.startswith("no_") and r["to"]==w) or (k.startswith("only_") and r["to"]!=w):
                    flag("source_turn",k)
    # Via-way restrictions need exact relation path expansion, not a geometry guess.
    collapsed=[w for i,w in enumerate(ids) if not i or w!=ids[i-1]]
    for r in via_restrictions:
        prefix=[r["from"]]+r["vias"]
        if any(collapsed[i:i+len(prefix)]==prefix for i in range(len(collapsed)-len(prefix)+1)):
            unknown.append({"relation":r["id"],"reason":"via-way relation requires independent case review"})
    return {"status":"flagged" if flags else "unresolved" if unknown else "no_source_flag",
            "flags":flags,"unresolved":unknown}

def main():
    import diagnose
    import ladder
    p=argparse.ArgumentParser();p.add_argument("pbf");p.add_argument("directory");p.add_argument("rung",type=int)
    a=p.parse_args();d=Path(a.directory)
    reader=diagnose.Reader(ladder.RUNGS[a.rung]["box"]);reader.apply_file(a.pbf,locations=True)
    rows=json.loads((d/"drivemate.json").read_text())["rows"]
    diag=json.loads((d/"diagnose.json").read_text())["rules"].get("drivemate",{})
    out={}
    for r in rows:
        result=audit_route(r,reader.ways,reader.barriers,reader.restrictions,reader.via_way_restrictions,diagnose)
        result["geometry_flags"]=diag.get(r["id"],[])
        out[r["id"]]=result
    counts={k:sum(r["status"]==k for r in out.values()) for k in ("flagged","unresolved","no_source_flag","no_route")}
    counts["geometry_flagged_without_source_flag"]=sum(bool(r["geometry_flags"]) and not r["flags"] for r in out.values())
    counts["geometry_flagged_and_source_flagged"]=sum(bool(r["geometry_flags"]) and bool(r["flags"]) for r in out.values())
    counts["any_unresolved"]=sum(bool(r["unresolved"]) for r in out.values())
    (d/"exact-source-audit.json").write_text(json.dumps({"counts":counts,"cases":out},indent=2))
    print("EXACT_SOURCE_AUDIT",json.dumps(counts,sort_keys=True))
    print("Source tag screening only; unresolved or flagged cases must be reviewed.")
if __name__=="__main__":main()
