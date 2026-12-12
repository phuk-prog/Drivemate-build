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
        # The pinned compiler emits one graph edge per adjacent OSM way-node
        # pair. Match that exact directed source edge; node membership alone
        # can select the wrong branch when a way revisits a node.
        matches=[(k,k+1) for k in range(len(source)-1)
                 if source[k]==nodes[i] and source[k+1]==nodes[i+1]]
        matches.extend((k+1,k) for k in range(len(source)-1)
                       if source[k+1]==nodes[i] and source[k]==nodes[i+1])
        if len(matches)!=1:
            unknown.append({"edge":i,"way":w,"reason":"source edge missing or ambiguous"});continue
        x,y=matches[0];tags=way["tags"]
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
    # Expand via-way relations against the traced, ordered way path and pinned source
    # nodes. Seeing only "from + via" is not enough: a no_* restriction applies only
    # when the route exits onto its "to" way, while an only_* restriction applies
    # when it exits onto a different way.
    runs=[]
    for edge_i,wid in enumerate(ids):
        if not runs or runs[-1]["way"]!=wid:
            runs.append({"way":wid,"first":edge_i,"last":edge_i})
        else:
            runs[-1]["last"]=edge_i
    for r in via_restrictions:
        prefix=[r["from"]]+r["vias"]
        for start in range(len(runs)-len(prefix)+1):
            path=runs[start:start+len(prefix)]
            if [x["way"] for x in path]!=prefix:
                continue
            # Confirm every transition used by the relation is present in both
            # ways in the pinned source snapshot before making a restriction claim.
            connected=True
            for left,right in zip(path,path[1:]):
                junction=nodes[left["last"]+1]
                left_way=ways.get(left["way"]);right_way=ways.get(right["way"])
                if (not left_way or not right_way or
                        junction not in {n[0] for n in left_way["nodes"]} or
                        junction not in {n[0] for n in right_way["nodes"]}):
                    connected=False
                    break
            if not connected:
                unknown.append({"relation":r["id"],"reason":"via-way route transition not confirmed against pinned source"})
                continue
            outgoing_i=start+len(prefix)
            if outgoing_i>=len(runs):
                continue
            outgoing=runs[outgoing_i]["way"]
            kind=r.get("kind","")
            if kind.startswith("no_") and outgoing==r["to"]:
                flags.append({"edge":runs[outgoing_i]["first"],"way":outgoing,"kind":"source_turn","why":kind,"relation":r["id"]})
            elif kind.startswith("only_") and outgoing!=r["to"]:
                flags.append({"edge":runs[outgoing_i]["first"],"way":outgoing,"kind":"source_turn","why":kind,"relation":r["id"]})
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
    from collections import Counter
    reasons=Counter()
    for result in out.values():
        for item in result["unresolved"]:
            reason=item.get("reason","unspecified") if isinstance(item,dict) else str(item)
            reasons[reason]+=1
    (d/"exact-source-audit.json").write_text(json.dumps({"counts":counts,"unresolved_reasons":dict(sorted(reasons.items())),"cases":out},indent=2))
    print("EXACT_SOURCE_AUDIT",json.dumps(counts,sort_keys=True))
    print("EXACT_SOURCE_UNRESOLVED_REASONS",json.dumps(dict(sorted(reasons.items())),sort_keys=True))
    print("Source tag screening only; unresolved or flagged cases must be reviewed.")
if __name__=="__main__":main()
